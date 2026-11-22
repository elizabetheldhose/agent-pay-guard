package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.InferenceConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.SpecificToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The assistant's model over the Bedrock Converse API. Our tool definitions become Converse tool specs
 * unchanged, tool calls come back as {@link ToolCall}s, and the response's token counts become {@link Usage}.
 *
 * <p>No credentials here: the injected client was built with the default credential chain. Nothing in a
 * request or response is logged.</p>
 */
public class BedrockLlmClient implements LlmClient {
    private static final String EMPTY = "(empty)";

    private final BedrockRuntimeClient bedrock;
    private final String modelId;
    private final int maxOutputTokens;
    private final ObjectMapper json;

    public BedrockLlmClient(BedrockRuntimeClient bedrock, String modelId, int maxOutputTokens, ObjectMapper json) {
        this.bedrock = bedrock;
        this.modelId = modelId;
        this.maxOutputTokens = maxOutputTokens;
        this.json = json;
    }

    @Override
    public LlmResponse generate(LlmRequest request) {
        ConverseRequest.Builder converse = ConverseRequest.builder()
                .modelId(modelId)
                .system(SystemContentBlock.fromText(request.systemPrompt()))
                .messages(toMessages(request.messages()))
                .inferenceConfig(InferenceConfiguration.builder().maxTokens(maxOutputTokens).build());
        if (request.tools() != null && !request.tools().isEmpty()) {
            ToolConfiguration.Builder tools = ToolConfiguration.builder().tools(request.tools().stream()
                    .map(this::toTool).toList());
            boolean scopeOnly = request.phase() == Phase.INTENT
                    && request.tools().stream().anyMatch(t -> SUBMIT_SCOPE.equals(t.name()));
            if (scopeOnly) {
                // The intent step must answer through submit_scope, never with free text.
                tools.toolChoice(ToolChoice.fromTool(SpecificToolChoice.builder().name(SUBMIT_SCOPE).build()));
            }
            converse.toolConfig(tools.build());
        }
        try {
            return toResponse(bedrock.converse(converse.build()));
        } catch (BedrockRuntimeException e) {
            // Only throttling is retried (by the gateway). Any other service error, 5xx included, propagates as is.
            if (e instanceof ThrottlingException || e.isThrottlingException() || e.statusCode() == 429) {
                throw new LlmThrottledException("The model service is throttling requests", e);
            }
            throw e;
        } catch (ApiCallTimeoutException | ApiCallAttemptTimeoutException e) {
            throw new LlmTimeoutException(0);
        }
    }

    // ---- Request mapping ---------------------------------------------------------------------

    /**
     * Converse needs strictly alternating roles, and every tool result of one assistant turn in the single
     * user message that follows it, so consecutive turns of the same role are merged.
     */
    private List<software.amazon.awssdk.services.bedrockruntime.model.Message> toMessages(List<Message> messages) {
        List<ConversationRole> roles = new ArrayList<>();
        List<List<ContentBlock>> blocks = new ArrayList<>();
        for (Message message : messages) {
            ConversationRole role = message.role() == Role.ASSISTANT ? ConversationRole.ASSISTANT : ConversationRole.USER;
            List<ContentBlock> content = switch (message.role()) {
                case USER -> List.of(ContentBlock.fromText(nonBlank(message.text())));
                case TOOL -> List.of(ContentBlock.fromToolResult(ToolResultBlock.builder()
                        .toolUseId(message.toolCallId())
                        .content(ToolResultContentBlock.fromText(nonBlank(message.text())))
                        .build()));
                case ASSISTANT -> assistantBlocks(message);
            };
            if (!roles.isEmpty() && roles.get(roles.size() - 1) == role) {
                blocks.get(blocks.size() - 1).addAll(content);
            } else {
                roles.add(role);
                blocks.add(new ArrayList<>(content));
            }
        }
        List<software.amazon.awssdk.services.bedrockruntime.model.Message> out = new ArrayList<>();
        for (int i = 0; i < roles.size(); i++) {
            out.add(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                    .role(roles.get(i)).content(blocks.get(i)).build());
        }
        return out;
    }

    private List<ContentBlock> assistantBlocks(Message message) {
        List<ContentBlock> content = new ArrayList<>();
        if (message.text() != null && !message.text().isBlank()) {
            content.add(ContentBlock.fromText(message.text()));
        }
        for (ToolCall call : message.toolCalls()) {
            content.add(ContentBlock.fromToolUse(ToolUseBlock.builder().toolUseId(call.id()).name(call.name())
                    .input(toDocument(call.arguments())).build()));
        }
        if (content.isEmpty()) {
            content.add(ContentBlock.fromText(EMPTY));
        }
        return content;
    }

    private Tool toTool(ToolDefinition definition) {
        return Tool.fromToolSpec(ToolSpecification.builder()
                .name(definition.name())
                .description(definition.description())
                .inputSchema(ToolInputSchema.fromJson(toDocument(definition.inputSchema())))
                .build());
    }

    private static String nonBlank(String text) {
        return text == null || text.isBlank() ? EMPTY : text;
    }

    // ---- Response mapping --------------------------------------------------------------------

    private LlmResponse toResponse(ConverseResponse response) {
        Usage usage = response.usage() == null ? new Usage(0, 0)
                : new Usage(orZero(response.usage().inputTokens()), orZero(response.usage().outputTokens()));
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        if (response.output() != null && response.output().message() != null) {
            for (ContentBlock block : response.output().message().content()) {
                if (block.text() != null) {
                    text.append(block.text());
                } else if (block.toolUse() != null) {
                    ToolUseBlock use = block.toolUse();
                    calls.add(new ToolCall(use.toolUseId(), use.name(), toJson(use.input())));
                }
            }
        }
        StopReason stop = response.stopReason();
        if (!calls.isEmpty() && stop == StopReason.MAX_TOKENS) {
            throw new LlmCallException("The model's answer was cut off in the middle of a tool call", usage);
        }
        if (calls.isEmpty() && text.toString().isBlank() && stop != StopReason.END_TURN) {
            throw new LlmCallException("The model returned no usable answer (" + stop + ")", usage);
        }
        return new LlmResponse(calls, text.isEmpty() ? null : text.toString(), usage);
    }

    private static long orZero(Integer value) {
        return value == null ? 0 : value;
    }

    // ---- JSON <-> Document -------------------------------------------------------------------

    static Document toDocument(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return Document.fromNull();
        }
        if (node.isObject()) {
            Map<String, Document> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> map.put(e.getKey(), toDocument(e.getValue())));
            return Document.fromMap(map);
        }
        if (node.isArray()) {
            List<Document> list = new ArrayList<>();
            node.forEach(e -> list.add(toDocument(e)));
            return Document.fromList(list);
        }
        if (node.isBoolean()) {
            return Document.fromBoolean(node.asBoolean());
        }
        if (node.isIntegralNumber()) {
            return Document.fromNumber(node.asLong());
        }
        if (node.isNumber()) {
            return Document.fromNumber(node.asDouble());
        }
        return Document.fromString(node.asText());
    }

    JsonNode toJson(Document document) {
        if (document == null || document.isNull()) {
            return json.nullNode();
        }
        if (document.isMap()) {
            ObjectNode object = json.createObjectNode();
            document.asMap().forEach((k, v) -> object.set(k, toJson(v)));
            return object;
        }
        if (document.isList()) {
            ArrayNode array = json.createArrayNode();
            document.asList().forEach(v -> array.add(toJson(v)));
            return array;
        }
        if (document.isBoolean()) {
            return json.getNodeFactory().booleanNode(document.asBoolean());
        }
        if (document.isNumber()) {
            BigDecimal number = document.asNumber().bigDecimalValue();
            return number.stripTrailingZeros().scale() <= 0
                    ? json.getNodeFactory().numberNode(number.longValue())
                    : json.getNodeFactory().numberNode(number.doubleValue());
        }
        return json.getNodeFactory().textNode(document.asString());
    }
}
