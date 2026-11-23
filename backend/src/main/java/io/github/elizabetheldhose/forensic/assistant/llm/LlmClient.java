package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * The model behind the assistant. Given a system prompt, the conversation and the tool
 * definitions it returns either tool calls or a final message, plus token counts. A Bedrock
 * implementation plugs in by implementing this interface only; nothing else changes.
 *
 * <p>Two phases use the same interface: INTENT (one pseudo-tool, {@link #SUBMIT_SCOPE}, whose
 * arguments become the task's TaskScope) and AGENT (the shopping tools).</p>
 */
public interface LlmClient {
    String SUBMIT_SCOPE = "submit_scope";

    LlmResponse generate(LlmRequest request);

    /**
     * Whether the INTENT step is guaranteed to answer through {@link #SUBMIT_SCOPE} (Bedrock forces the tool).
     * A client that cannot force it (Ollama) may answer in plain text, so the caller re-asks once.
     */
    default boolean forcesToolChoice() {
        return true;
    }

    enum Phase { INTENT, AGENT }

    enum Role { USER, ASSISTANT, TOOL }

    record ToolDefinition(String name, String description, JsonNode inputSchema) {}

    record ToolCall(String id, String name, JsonNode arguments) {}

    /** A conversation turn. ASSISTANT turns may carry toolCalls; TOOL turns answer one call by toolCallId. */
    record Message(Role role, String text, List<ToolCall> toolCalls, String toolCallId) {
        public static Message user(String text) {
            return new Message(Role.USER, text, List.of(), null);
        }

        public static Message assistant(String text, List<ToolCall> calls) {
            return new Message(Role.ASSISTANT, text, calls, null);
        }

        public static Message tool(String toolCallId, String text) {
            return new Message(Role.TOOL, text, List.of(), toolCallId);
        }
    }

    /**
     * @param taskId identifies the task (the scripted client keys its script on it)
     * @param facts  the trusted data the INTENT prompt was built from, as structured values; a real
     *               model reads the same facts from the messages, so it can ignore this
     */
    record LlmRequest(Phase phase, String taskId, String systemPrompt, List<Message> messages,
                      List<ToolDefinition> tools, Map<String, Object> facts) {}

    record Usage(long inputTokens, long outputTokens) {}

    /** Either toolCalls (non-empty) or text (a final message). */
    record LlmResponse(List<ToolCall> toolCalls, String text, Usage usage) {
        public boolean isFinal() {
            return toolCalls == null || toolCalls.isEmpty();
        }
    }
}
