package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The assistant's model over a local Ollama server ({@code POST /api/chat}, no streaming). Tool definitions are
 * sent as they are, tool calls come back as {@link ToolCall}s and the reply's token counts become {@link Usage}.
 *
 * <p>Ollama cannot force a tool call, so {@link #forcesToolChoice()} is false and the INTENT step re-asks once.
 * "think" is never sent. The only caller is {@code MeteredLlm}, which applies the caps, the call timeout and the
 * logging; this class holds no state beyond a counter for tool-call ids. Nothing in a request or reply is
 * logged.</p>
 *
 * <p>The call timeout is enforced by {@code MeteredLlm} interrupting the calling thread. {@link HttpClient#send}
 * then cancels the exchange, which closes the connection, so Ollama stops generating (it serves one request at a
 * time on a small machine; a request left running would block the next call). A test proves the connection is
 * closed. The request's own timeout is a backstop slightly later than the gateway's.</p>
 */
public class OllamaLlmClient implements LlmClient {
    private static final Duration BACKSTOP = Duration.ofSeconds(5);

    /**
     * Ids must be unique across a whole conversation, so they come from a counter, not from the reply, and
     * across a restart too, so each client starts with its own random prefix: "call_&lt;prefix&gt;_&lt;n&gt;".
     */
    private final String idPrefix = Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong() >>> 8);
    private final AtomicLong callIds = new AtomicLong();
    private final Duration backstop;
    private final HttpClient http;
    private final URI chatUri;
    private final String model;
    private final int maxOutputTokens;
    private final AssistantProperties.Ollama settings;
    private final Supplier<Duration> callTimeout;
    private final ObjectMapper json;

    public OllamaLlmClient(HttpClient http, AssistantProperties.Ollama settings, String model, int maxOutputTokens,
                           Supplier<Duration> callTimeout, ObjectMapper json) {
        this(http, settings, model, maxOutputTokens, callTimeout, BACKSTOP, json);
    }

    /** @param backstop how much later than the call timeout the HTTP request itself gives up (a test shortens it) */
    OllamaLlmClient(HttpClient http, AssistantProperties.Ollama settings, String model, int maxOutputTokens,
                    Supplier<Duration> callTimeout, Duration backstop, ObjectMapper json) {
        this.backstop = backstop;
        this.http = http;
        this.settings = settings;
        this.model = model;
        this.maxOutputTokens = maxOutputTokens;
        this.callTimeout = callTimeout;
        this.json = json;
        String base = settings.baseUrl().endsWith("/")
                ? settings.baseUrl().substring(0, settings.baseUrl().length() - 1) : settings.baseUrl();
        this.chatUri = URI.create(base + "/api/chat");
    }

    @Override
    public boolean forcesToolChoice() {
        return false;
    }

    @Override
    public LlmResponse generate(LlmRequest request) {
        HttpRequest chat = HttpRequest.newBuilder(chatUri)
                .timeout(callTimeout.get().plus(backstop))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(request)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(chat, HttpResponse.BodyHandlers.ofString());
        } catch (HttpConnectTimeoutException e) {
            throw new LlmUnavailableException(e);
        } catch (HttpTimeoutException e) {
            throw new LlmTimeoutException(0);
        } catch (InterruptedException e) {
            // MeteredLlm gave up on this call; send() has already cancelled the exchange.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The call to the local model was cancelled");
        } catch (IOException e) {
            // Not running, wrong address, or the connection dropped: say so, instead of a generic failure.
            throw new LlmUnavailableException(e);
        }
        if (response.statusCode() == 404) {
            throw new LlmModelNotFoundException(model);
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException("The local model answered with HTTP " + response.statusCode());
        }
        try {
            return toResponse(json.readTree(response.body()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The local model's answer was not JSON");
        }
    }

    // ---- Request mapping ---------------------------------------------------------------------

    private String body(LlmRequest request) {
        ObjectNode body = json.createObjectNode();
        body.put("model", model);
        body.put("stream", false);
        ArrayNode messages = body.putArray("messages");
        if (request.systemPrompt() != null && !request.systemPrompt().isBlank()) {
            messages.addObject().put("role", "system").put("content", request.systemPrompt());
        }
        Map<String, String> nameById = new HashMap<>();
        for (Message message : request.messages()) {
            ObjectNode node = messages.addObject();
            switch (message.role()) {
                case USER -> node.put("role", "user").put("content", nonNull(message.text()));
                case ASSISTANT -> {
                    node.put("role", "assistant").put("content", nonNull(message.text()));
                    if (message.toolCalls() != null && !message.toolCalls().isEmpty()) {
                        ArrayNode calls = node.putArray("tool_calls");
                        for (ToolCall call : message.toolCalls()) {
                            nameById.put(call.id(), call.name());
                            ObjectNode function = calls.addObject().putObject("function");
                            function.put("name", call.name());
                            function.set("arguments", call.arguments() == null ? json.createObjectNode() : call.arguments());
                        }
                    }
                }
                case TOOL -> node.put("role", "tool").put("tool_name", nameById.getOrDefault(message.toolCallId(), ""))
                        .put("content", nonNull(message.text()));
            }
        }
        if (request.tools() != null && !request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolDefinition tool : request.tools()) {
                ObjectNode function = tools.addObject().put("type", "function").putObject("function");
                function.put("name", tool.name());
                function.put("description", tool.description() == null ? "" : tool.description());
                function.set("parameters", tool.inputSchema());
            }
        }
        ObjectNode options = body.putObject("options");
        options.put("num_ctx", settings.numCtx());
        options.put("num_predict", maxOutputTokens);
        if (settings.temperature() != null) {
            options.put("temperature", settings.temperature());
        }
        if (settings.seed() != null) {
            options.put("seed", settings.seed());
        }
        putKeepAlive(body, settings.keepAlive());
        try {
            return json.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A bare number is seconds (-1 keeps the model loaded); anything else is a duration such as 10m. */
    private static void putKeepAlive(ObjectNode body, String keepAlive) {
        try {
            body.put("keep_alive", Long.parseLong(keepAlive.strip()));
        } catch (NumberFormatException duration) {
            body.put("keep_alive", keepAlive.strip());
        }
    }

    private static String nonNull(String text) {
        return text == null ? "" : text;
    }

    // ---- Response mapping --------------------------------------------------------------------

    private LlmResponse toResponse(JsonNode reply) {
        Usage usage = new Usage(reply.path("prompt_eval_count").asLong(0), reply.path("eval_count").asLong(0));
        // A prompt as long as the whole window means the start of it may have been cut off without a word.
        if (usage.inputTokens() >= settings.numCtx() * settings.truncationRatio()) {
            throw new LlmContextTruncatedException(usage, settings.numCtx());
        }
        JsonNode message = reply.path("message");
        String text = message.path("content").asText("");
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            JsonNode function = call.path("function");
            String name = function.path("name").asText("");
            if (name.isBlank()) {
                throw new LlmCallException("The model returned a tool call without a name", usage);
            }
            calls.add(new ToolCall("call_" + idPrefix + "_" + callIds.incrementAndGet(), name, arguments(function.path("arguments"), usage)));
        }
        String done = reply.path("done_reason").asText("");
        if (!calls.isEmpty() && "length".equals(done)) {
            throw new LlmCallException("The model's answer was cut off in the middle of a tool call", usage);
        }
        if (calls.isEmpty() && text.isBlank() && !"stop".equals(done)) {
            throw new LlmCallException("The model returned no usable answer (" + done + ")", usage);
        }
        return new LlmResponse(calls, text.isBlank() ? null : text, usage);
    }

    /** Arguments are a JSON object; a JSON object written as a string is accepted, anything else is unusable. */
    private JsonNode arguments(JsonNode raw, Usage usage) {
        if (raw.isMissingNode() || raw.isNull()) {
            return json.createObjectNode();
        }
        if (raw.isTextual()) {
            try {
                raw = json.readTree(raw.asText());
            } catch (JsonProcessingException e) {
                throw new LlmCallException("The model's tool-call arguments were not valid JSON", usage);
            }
        }
        if (!raw.isObject()) {
            throw new LlmCallException("The model's tool-call arguments were not a JSON object", usage);
        }
        return raw;
    }
}
