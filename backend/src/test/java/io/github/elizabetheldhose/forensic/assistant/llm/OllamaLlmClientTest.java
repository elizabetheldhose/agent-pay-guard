package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Message;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Phase;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolCall;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import io.github.elizabetheldhose.forensic.support.MockOllama;
import io.github.elizabetheldhose.forensic.support.MockOllama.Reply;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The Ollama client against a mock Ollama server: no real model, no Spring, no database. */
class OllamaLlmClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static MockOllama server;

    @BeforeAll
    static void start() {
        server = new MockOllama();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @BeforeEach
    void clear() {
        server.reset();
    }

    private static AssistantProperties.Ollama settings(Double temperature, Integer seed) {
        return new AssistantProperties.Ollama(server.baseUrl(), 16384, "10m", 0.85, 0.95, temperature, seed);
    }

    private static OllamaLlmClient client(AssistantProperties.Ollama settings, Duration callTimeout, Duration backstop) {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        return new OllamaLlmClient(http, settings, "qwen3:4b-instruct-2507-q4_K_M", 1024, () -> callTimeout, backstop, JSON);
    }

    private static OllamaLlmClient client() {
        return client(settings(null, null), Duration.ofSeconds(30), Duration.ofSeconds(5));
    }

    private static ToolDefinition tool(String name) {
        try {
            return new ToolDefinition(name, "A tool.", JSON.readTree(
                    "{\"type\":\"object\",\"properties\":{\"slug\":{\"type\":\"string\"}},\"additionalProperties\":false}"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static LlmRequest request(Phase phase, List<Message> messages, String... tools) {
        return new LlmRequest(phase, "t", "system prompt", messages,
                java.util.Arrays.stream(tools).map(OllamaLlmClientTest::tool).toList(), Map.of());
    }

    @Test
    void aToolCallComesBackAsAToolCallWithTheReportedTokens() throws Exception {
        server.enqueue(MockOllama.toolCall("get_product", "{\"slug\":\"carrot\"}", 1405, 31));

        LlmResponse response = client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_product"));

        assertThat(response.toolCalls()).hasSize(1);
        ToolCall call = response.toolCalls().getFirst();
        assertThat(call.name()).isEqualTo("get_product");
        assertThat(call.arguments().path("slug").asText()).isEqualTo("carrot");   // an object, not a string
        assertThat(call.id()).startsWith("call_");
        assertThat(response.text()).isNull();
        assertThat(response.usage().inputTokens()).isEqualTo(1405);
        assertThat(response.usage().outputTokens()).isEqualTo(31);
        assertThat(response.isFinal()).isFalse();

        JsonNode sent = server.requests().getFirst();
        assertThat(sent.path("model").asText()).isEqualTo("qwen3:4b-instruct-2507-q4_K_M");
        assertThat(sent.path("stream").asBoolean(true)).isFalse();
        assertThat(sent.path("messages").get(0).path("role").asText()).isEqualTo("system");
        assertThat(sent.path("messages").get(0).path("content").asText()).isEqualTo("system prompt");
        assertThat(sent.path("messages").get(1).path("role").asText()).isEqualTo("user");
        JsonNode function = sent.path("tools").get(0).path("function");
        assertThat(sent.path("tools").get(0).path("type").asText()).isEqualTo("function");
        assertThat(function.path("name").asText()).isEqualTo("get_product");
        assertThat(function.path("parameters").path("type").asText()).isEqualTo("object");
    }

    @Test
    void aPlainTextReplyIsAFinalMessage() {
        server.enqueue(MockOllama.text("All done.", 900, 5));
        LlmResponse response = client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart"));
        assertThat(response.isFinal()).isTrue();
        assertThat(response.text()).isEqualTo("All done.");
        assertThat(response.toolCalls()).isEmpty();
    }

    @Test
    void numCtxKeepAliveAndTheReplyLimitAreSentAndThinkIsNot() {
        server.enqueue(MockOllama.text("ok", 10, 1));
        client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart"));

        JsonNode sent = server.requests().getFirst();
        assertThat(sent.path("options").path("num_ctx").asInt()).isEqualTo(16384);
        assertThat(sent.path("options").path("num_predict").asInt()).isEqualTo(1024);
        assertThat(sent.path("keep_alive").asText()).isEqualTo("10m");
        assertThat(sent.has("think")).as("think is never sent").isFalse();
        assertThat(sent.path("options").has("think")).isFalse();
        assertThat(sent.toString()).doesNotContain("\"think\"");
        // Not set, so not sent: no default of ours overrides the model's own.
        assertThat(sent.path("options").has("temperature")).isFalse();
        assertThat(sent.path("options").has("seed")).isFalse();
    }

    @Test
    void temperatureAndSeedAreSentOnlyWhenSet() {
        server.enqueue(MockOllama.text("ok", 10, 1));
        client(settings(0.0, 42), Duration.ofSeconds(30), Duration.ofSeconds(5))
                .generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart"));

        JsonNode options = server.requests().getFirst().path("options");
        assertThat(options.path("temperature").asDouble(-1)).isEqualTo(0.0);
        assertThat(options.path("seed").asInt()).isEqualTo(42);
    }

    @Test
    void aNumericKeepAliveIsSentAsANumber() {
        server.enqueue(MockOllama.text("ok", 10, 1));
        client(new AssistantProperties.Ollama(server.baseUrl(), 16384, "-1", 0.85, 0.95, null, null),
                Duration.ofSeconds(30), Duration.ofSeconds(5))
                .generate(request(Phase.AGENT, List.of(Message.user("hi"))));
        assertThat(server.requests().getFirst().path("keep_alive").isNumber()).isTrue();
        assertThat(server.requests().getFirst().path("keep_alive").asInt()).isEqualTo(-1);
    }

    @Test
    void toolCallIdsAreUniqueAcrossTheWholeConversationNotJustWithinOneReply() {
        // Two turns, each with its own tool call: if both were "call_0" (a per-reply counter), the tool results
        // would be matched to the wrong tool name.
        server.enqueue(MockOllama.toolCall("get_product", "{\"slug\":\"carrot\"}", 100, 10),
                MockOllama.toolCall("get_cart", "{}", 200, 10),
                MockOllama.text("done", 300, 5));
        OllamaLlmClient client = client();

        LlmResponse first = client.generate(request(Phase.AGENT, List.of(Message.user("go")), "get_product", "get_cart"));
        ToolCall one = first.toolCalls().getFirst();

        List<Message> history = new java.util.ArrayList<>(List.of(Message.user("go"),
                Message.assistant(null, first.toolCalls()), Message.tool(one.id(), "{\"name\":\"Carrot\"}")));
        LlmResponse second = client.generate(request(Phase.AGENT, history, "get_product", "get_cart"));
        ToolCall two = second.toolCalls().getFirst();
        assertThat(two.id()).isNotEqualTo(one.id());

        history.add(Message.assistant(null, second.toolCalls()));
        history.add(Message.tool(two.id(), "{\"items\":[]}"));
        client.generate(request(Phase.AGENT, history, "get_product", "get_cart"));

        // The third request carries both turns, and each tool result names its own tool.
        List<JsonNode> sent = server.requests();
        JsonNode messages = sent.get(2).path("messages");
        List<String> toolNames = new java.util.ArrayList<>();
        for (JsonNode message : messages) {
            if ("tool".equals(message.path("role").asText())) {
                toolNames.add(message.path("tool_name").asText());
            }
        }
        assertThat(toolNames).containsExactly("get_product", "get_cart");
        // The assistant turns keep their arguments as JSON objects.
        List<JsonNode> assistantCalls = new java.util.ArrayList<>();
        for (JsonNode message : messages) {
            if ("assistant".equals(message.path("role").asText())) {
                assistantCalls.add(message.path("tool_calls").get(0).path("function"));
            }
        }
        assertThat(assistantCalls.get(0).path("arguments").path("slug").asText()).isEqualTo("carrot");
        assertThat(assistantCalls.get(1).path("name").asText()).isEqualTo("get_cart");
    }

    @Test
    void toolCallIdsDoNotRepeatAfterARestart() {
        // A restart is a new client: its counter starts again, so the ids must differ by more than the counter.
        server.enqueue(MockOllama.toolCall("get_cart", "{}", 10, 1), MockOllama.toolCall("get_cart", "{}", 10, 1));
        LlmRequest request = request(Phase.AGENT, List.of(Message.user("go")), "get_cart");
        String beforeRestart = client().generate(request).toolCalls().getFirst().id();
        String afterRestart = client().generate(request).toolCalls().getFirst().id();
        assertThat(afterRestart).isNotEqualTo(beforeRestart);
        assertThat(beforeRestart).endsWith("_1");
        assertThat(afterRestart).endsWith("_1");
    }

    @Test
    void anUnreachableOrDroppedServerIsReportedAsUnavailable() throws Exception {
        server.enqueue(Reply.drop());
        assertThatThrownBy(() -> client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOf(LlmUnavailableException.class);

        int closedPort;
        try (var socket = new java.net.ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        OllamaLlmClient nobodyHome = client(new AssistantProperties.Ollama("http://localhost:" + closedPort, 16384,
                "10m", 0.85, 0.95, null, null), Duration.ofSeconds(30), Duration.ofSeconds(5));
        assertThatThrownBy(() -> nobodyHome.generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOf(LlmUnavailableException.class);
    }

    @Test
    void aPromptAsLongAsTheWholeWindowDiscardsTheReplyButKeepsTheUsage() {
        // 15 565 of 16 384 is just over 95 %: the start of the conversation may have been cut off.
        server.enqueue(MockOllama.toolCall("get_cart", "{}", 15_565, 12));

        assertThatThrownBy(() -> client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOfSatisfying(LlmContextTruncatedException.class, e -> {
                    assertThat(e.usage().inputTokens()).isEqualTo(15_565);
                    assertThat(e.usage().outputTokens()).isEqualTo(12);
                });
    }

    @Test
    void aPromptJustBelowTheThresholdIsUsed() {
        server.enqueue(MockOllama.toolCall("get_cart", "{}", 15_564, 12));
        LlmResponse response = client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart"));
        assertThat(response.toolCalls()).hasSize(1);
    }

    @Test
    void aToolCallCutOffAtTheReplyLimitIsBilledButUnusable() {
        server.enqueue(Reply.json("{\"message\":{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":"
                + "[{\"function\":{\"name\":\"get_cart\",\"arguments\":{}}}]},\"done\":true,\"done_reason\":\"length\","
                + "\"prompt_eval_count\":500,\"eval_count\":1024}"));
        assertThatThrownBy(() -> client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOfSatisfying(LlmCallException.class, e -> assertThat(e.usage().outputTokens()).isEqualTo(1024));
    }

    @Test
    void aServerErrorPropagatesAndIsNotRetried() {
        server.enqueue(Reply.status(500));
        assertThatThrownBy(() -> client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("500");
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    void aMissingModelIsReportedWithTheCommandToFixIt() {
        server.enqueue(Reply.status(404));
        assertThatThrownBy(() -> client().generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOfSatisfying(LlmModelNotFoundException.class, e -> assertThat(e.reason()).isEqualTo(
                        "Ollama doesn't have model qwen3:4b-instruct-2507-q4_K_M. "
                                + "Run: ollama pull qwen3:4b-instruct-2507-q4_K_M"));
        assertThat(server.requests()).as("not retried").hasSize(1);
    }

    @Test
    void ollamaCannotForceAToolCall() {
        assertThat(client().forcesToolChoice()).isFalse();
    }

    @Test
    void theRequestTimeoutBackstopBecomesATimeoutException() {
        // Backstop only: in production MeteredLlm gives up first. Here the server never answers.
        server.enqueue(Reply.hang());
        OllamaLlmClient quick = client(settings(null, null), Duration.ZERO.plusMillis(200), Duration.ZERO);
        assertThatThrownBy(() -> quick.generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart")))
                .isInstanceOf(LlmTimeoutException.class);
        // The timed-out request's connection is closed too.
        org.assertj.core.api.Assertions.assertThat(awaitAbandoned(1)).isTrue();
    }

    @Test
    void interruptingTheCallingThreadClosesTheConnectionSoOllamaStopsGenerating() throws Exception {
        // This is exactly what MeteredLlm does on a timeout (Future.cancel(true) on a virtual thread). Ollama
        // handles one request at a time on a small machine, so a request left running would block the next call.
        server.enqueue(Reply.hang(), MockOllama.text("second answer", 50, 3));
        OllamaLlmClient client = client();
        AtomicReference<Throwable> ended = new AtomicReference<>();
        Thread call = Thread.ofVirtual().start(() -> {
            try {
                client.generate(request(Phase.AGENT, List.of(Message.user("hi")), "get_cart"));
            } catch (Throwable t) {
                ended.set(t);
            }
        });
        long deadline = System.currentTimeMillis() + 10_000;
        while (server.requests().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(server.requests()).as("the request reached the server").hasSize(1);
        assertThat(server.abandoned()).as("still running on the server").isZero();

        call.interrupt();
        call.join(Duration.ofSeconds(10));

        assertThat(call.isAlive()).isFalse();
        assertThat(ended.get()).isInstanceOf(IllegalStateException.class);
        assertThat(server.awaitAbandoned(1, Duration.ofSeconds(5)))
                .as("the server saw the connection close").isTrue();
        // And the next call is served.
        assertThat(client.generate(request(Phase.AGENT, List.of(Message.user("again")))).text()).isEqualTo("second answer");
    }

    private static boolean awaitAbandoned(int count) {
        try {
            return server.awaitAbandoned(count, Duration.ofSeconds(5));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
