package io.github.elizabetheldhose.forensic.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Message;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Phase;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolCall;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Bedrock client against a stubbed AWS client: no network, no credentials. */
class BedrockLlmClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BedrockRuntimeClient aws = mock(BedrockRuntimeClient.class);
    private final BedrockLlmClient client = new BedrockLlmClient(aws, "test-model", 1024, json);

    private ToolDefinition tool(String name) throws Exception {
        return new ToolDefinition(name, "A tool", json.readTree(
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"},\"quantity\":{\"type\":\"integer\"}}}"));
    }

    private ConverseResponse reply(StopReason stop, int in, int out, ContentBlock... blocks) {
        return ConverseResponse.builder().stopReason(stop).usage(TokenUsage.builder().inputTokens(in).outputTokens(out).build())
                .output(ConverseOutput.fromMessage(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                        .role(ConversationRole.ASSISTANT).content(blocks).build())).build();
    }

    private ConverseRequest sent() {
        ArgumentCaptor<ConverseRequest> captor = ArgumentCaptor.forClass(ConverseRequest.class);
        verify(aws).converse(captor.capture());
        return captor.getValue();
    }

    @Test
    void mapsTheRequestToConverse() throws Exception {
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.END_TURN, 1, 1, ContentBlock.fromText("ok")));
        ObjectMapper m = json;
        List<Message> messages = List.of(
                Message.user("Task: buy carrots"),
                Message.assistant("Looking", List.of(
                        new ToolCall("c1", "search", m.readTree("{\"query\":\"carrot\"}")),
                        new ToolCall("c2", "search", m.readTree("{\"query\":\"tomato\",\"quantity\":2}")))),
                Message.tool("c1", "{\"found\":1}"),
                Message.tool("c2", "{\"found\":2}"));

        client.generate(new LlmRequest(Phase.AGENT, "t", "system text", messages, List.of(tool("search")), Map.of()));

        ConverseRequest request = sent();
        assertThat(request.modelId()).isEqualTo("test-model");
        assertThat(request.system().get(0).text()).isEqualTo("system text");
        assertThat(request.inferenceConfig().maxTokens()).isEqualTo(1024);
        // Roles alternate; both tool results sit in the one user message after the assistant turn.
        assertThat(request.messages()).extracting(x -> x.role()).containsExactly(
                ConversationRole.USER, ConversationRole.ASSISTANT, ConversationRole.USER);
        var assistant = request.messages().get(1).content();
        assertThat(assistant).hasSize(3);
        assertThat(assistant.get(0).text()).isEqualTo("Looking");
        ToolUseBlock use = assistant.get(2).toolUse();
        assertThat(use.toolUseId()).isEqualTo("c2");
        assertThat(use.input().asMap().get("quantity").asNumber().intValue()).isEqualTo(2);
        var results = request.messages().get(2).content();
        assertThat(results).extracting(b -> b.toolResult().toolUseId()).containsExactly("c1", "c2");
        assertThat(results.get(0).toolResult().content().get(0).text()).isEqualTo("{\"found\":1}");
        // The tool definition's schema is passed through; the agent phase leaves the choice to the model.
        var spec = request.toolConfig().tools().get(0).toolSpec();
        assertThat(spec.name()).isEqualTo("search");
        assertThat(spec.inputSchema().json().asMap()).containsKey("properties");
        assertThat(request.toolConfig().toolChoice()).isNull();
    }

    @Test
    void theIntentStepMustAnswerThroughSubmitScope() throws Exception {
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.END_TURN, 1, 1, ContentBlock.fromText("x")));
        client.generate(new LlmRequest(Phase.INTENT, "t", "s", List.of(Message.user("hi")),
                List.of(tool(LlmClient.SUBMIT_SCOPE)), Map.of()));
        assertThat(sent().toolConfig().toolChoice().tool().name()).isEqualTo(LlmClient.SUBMIT_SCOPE);
    }

    @Test
    void parsesToolCallsAndUsage() {
        Document input = Document.fromMap(Map.of("query", Document.fromString("carrot"),
                "quantity", Document.fromNumber(3), "ratio", Document.fromNumber(0.5)));
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.TOOL_USE, 120, 45,
                ContentBlock.fromText("Searching"),
                ContentBlock.fromToolUse(ToolUseBlock.builder().toolUseId("u1").name("search").input(input).build())));

        LlmResponse response = client.generate(new LlmRequest(Phase.AGENT, "t", "s", List.of(Message.user("hi")), List.of(), Map.of()));

        assertThat(response.isFinal()).isFalse();
        assertThat(response.usage()).isEqualTo(new LlmClient.Usage(120, 45));
        ToolCall call = response.toolCalls().get(0);
        assertThat(call.id()).isEqualTo("u1");
        assertThat(call.name()).isEqualTo("search");
        JsonNode args = call.arguments();
        assertThat(args.get("query").asText()).isEqualTo("carrot");
        assertThat(args.get("quantity").isIntegralNumber()).isTrue();
        assertThat(args.get("quantity").asInt()).isEqualTo(3);
        assertThat(args.get("ratio").asDouble()).isEqualTo(0.5);
    }

    @Test
    void aTextAnswerIsFinal() {
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.END_TURN, 10, 5, ContentBlock.fromText("All done.")));
        LlmResponse response = client.generate(new LlmRequest(Phase.AGENT, "t", "s", List.of(Message.user("hi")), List.of(), Map.of()));
        assertThat(response.isFinal()).isTrue();
        assertThat(response.text()).isEqualTo("All done.");
    }

    @Test
    void aToolCallCutOffAtTheOutputLimitIsRefusedButItsTokensAreKept() {
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.MAX_TOKENS, 200, 1024,
                ContentBlock.fromToolUse(ToolUseBlock.builder().toolUseId("u").name("search")
                        .input(Document.fromMap(Map.of())).build())));
        assertThatThrownBy(() -> client.generate(new LlmRequest(Phase.AGENT, "t", "s", List.of(Message.user("hi")), List.of(), Map.of())))
                .isInstanceOfSatisfying(LlmCallException.class,
                        e -> assertThat(e.usage()).isEqualTo(new LlmClient.Usage(200, 1024)));
    }

    @Test
    void anAnswerWithNothingUsableIsNotTreatedAsFinished() {
        when(aws.converse(any(ConverseRequest.class))).thenReturn(reply(StopReason.CONTENT_FILTERED, 50, 0));
        assertThatThrownBy(() -> client.generate(new LlmRequest(Phase.AGENT, "t", "s", List.of(Message.user("hi")), List.of(), Map.of())))
                .isInstanceOf(LlmCallException.class);
    }

    // ---- Throttling is the only failure the gateway retries ------------------------------------------------

    private LlmRequest anyRequest() {
        return new LlmRequest(Phase.AGENT, "t", "s", List.of(Message.user("hi")), List.of(), Map.of());
    }

    @Test
    void aThrottlingExceptionBecomesAThrottledCall() {
        when(aws.converse(any(ConverseRequest.class))).thenThrow(
                ThrottlingException.builder().message("Too many requests").statusCode(429).build());
        assertThatThrownBy(() -> client.generate(anyRequest())).isInstanceOf(LlmThrottledException.class);
    }

    @Test
    void aThrottlingExceptionWithoutAStatusCodeIsStillThrottling() {
        when(aws.converse(any(ConverseRequest.class))).thenThrow(ThrottlingException.builder().message("slow down").build());
        assertThatThrownBy(() -> client.generate(anyRequest())).isInstanceOf(LlmThrottledException.class);
    }

    @Test
    void anyOtherHttp429BecomesAThrottledCall() {
        when(aws.converse(any(ConverseRequest.class))).thenThrow(
                BedrockRuntimeException.builder().message("Too Many Requests").statusCode(429).build());
        assertThatThrownBy(() -> client.generate(anyRequest())).isInstanceOf(LlmThrottledException.class);
    }

    @Test
    void aServerErrorIsNotThrottlingAndPropagatesUnchanged() {
        BedrockRuntimeException unavailable = (BedrockRuntimeException) BedrockRuntimeException.builder()
                .message("Service unavailable").statusCode(503).build();
        when(aws.converse(any(ConverseRequest.class))).thenThrow(unavailable);
        assertThatThrownBy(() -> client.generate(anyRequest())).isSameAs(unavailable);

        BedrockRuntimeException internal = (BedrockRuntimeException) BedrockRuntimeException.builder()
                .message("Internal error").statusCode(500).build();
        when(aws.converse(any(ConverseRequest.class))).thenThrow(internal);
        assertThatThrownBy(() -> client.generate(anyRequest())).isSameAs(internal);
    }

    @Test
    void anSdkTimeoutBecomesATimedOutCall() {
        when(aws.converse(any(ConverseRequest.class))).thenThrow(ApiCallTimeoutException.create(1000));
        assertThatThrownBy(() -> client.generate(anyRequest())).isInstanceOf(LlmTimeoutException.class);
    }
}
