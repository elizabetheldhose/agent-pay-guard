package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.LlmCallRow;
import io.github.elizabetheldhose.forensic.assistant.task.ContextWindowExceededException;
import io.github.elizabetheldhose.forensic.assistant.task.CostEstimator;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmContextTruncatedException;
import io.github.elizabetheldhose.forensic.support.MockOllama;
import io.github.elizabetheldhose.forensic.support.MockOllama.Reply;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The assistant on provider {@code ollama}, against a mock Ollama server (never a real one). Every model call
 * still goes through MeteredLlm, so the rows, caps and timeouts are the real ones.
 */
@TestPropertySource(properties = {
        "limely.assistant.llm.provider=ollama",
        "limely.assistant.llm.model-id=qwen3:4b-instruct-2507-q4_K_M"
})
// This class needs its own application context (another provider). Close it afterwards and keep its pool small,
// so it does not hold database connections that the contexts of later test classes need.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class AssistantOllamaTest extends AssistantCapsTestBase {
    private static final MockOllama OLLAMA = new MockOllama();
    private static final String MODEL = "qwen3:4b-instruct-2507-q4_K_M";

    @DynamicPropertySource
    static void ollama(DynamicPropertyRegistry registry) {
        registry.add("limely.assistant.llm.ollama.base-url", OLLAMA::baseUrl);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "10");
    }

    @AfterAll
    static void stopOllama() {
        OLLAMA.close();
    }

    @Autowired CostEstimator costs;

    @BeforeEach
    void resetOllama() {
        OLLAMA.reset();
    }

    // ---- helpers -------------------------------------------------------------------------------------

    private static Reply scope(long promptTokens) {
        return MockOllama.toolCall("submit_scope", intentOk(), promptTokens, 60);
    }

    private static Reply finish(long promptTokens) {
        return MockOllama.toolCall("finish", "{\"summary\":\"ok\"}", promptTokens, 20);
    }

    private String begin(User user) throws Exception {
        MvcResult result = startTaskRaw(user, "Please restock for me");
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return json(result).get("id").asText();
    }

    private List<LlmCallRow> rows(String id) {
        return repository.llmCalls(uuid(id));
    }

    private void assertFreeAndLogged(List<LlmCallRow> rows) {
        assertThat(rows).isNotEmpty().allSatisfy(row -> {
            assertThat(row.provider()).isEqualTo("ollama");
            assertThat(row.modelId()).isEqualTo(MODEL);
            assertThat(row.source()).isEqualTo("APP");
            assertThat(row.costMicroUsd()).isZero();
        });
    }

    // ---- configuration -------------------------------------------------------------------------------

    @Test
    void theOllamaLimitsAndPricesApply() {
        var caps = limits.caps();
        assertThat(caps.callTimeout()).isEqualTo(Duration.ofSeconds(120));
        assertThat(caps.maxDuration()).isEqualTo(Duration.ofMinutes(10));
        assertThat(caps.maxCalls()).as("other caps keep the defaults").isEqualTo(12);
        assertThat(caps.maxTotalTokens()).isEqualTo(60_000);
        assertThat(costs.microUsd(5_000_000, 5_000_000)).as("a local model is free").isZero();
        assertThat(limits.contextGuardTokens()).hasValue(13_926);   // 16384 x 0.85
    }

    // ---- normal run ----------------------------------------------------------------------------------

    @Test
    void aTaskRunsOnToolCallsAndEveryCallIsLoggedAtZeroCost() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(scope(1405), finish(1500));

        String id = begin(user);
        assertThat(await(id, "DONE")).isEqualTo("DONE");

        List<LlmCallRow> rows = rows(id);
        assertThat(rows).extracting(LlmCallRow::phase).containsExactly("INTENT", "AGENT");
        assertThat(rows).extracting(LlmCallRow::inputTokens).containsExactly(1405L, 1500L);
        assertThat(rows).extracting(LlmCallRow::outputTokens).containsExactly(60L, 20L);
        assertFreeAndLogged(rows);
        Map<String, Object> task = row(id);
        assertThat(number(task, "est_cost_micro_usd")).isZero();
        assertThat(number(task, "input_tokens")).isEqualTo(2905);
        assertThat(number(task, "model_calls")).isEqualTo(2);
        // Free calls never count toward the daily budget.
        assertThat(repository.appCostMicroUsd(Instant.EPOCH, Instant.now().plus(Duration.ofDays(2)))).isZero();

        // The first request is the INTENT call with only submit_scope; the second has the shopping tools.
        JsonNode intent = OLLAMA.requests().get(0);
        assertThat(intent.path("tools")).hasSize(1);
        assertThat(intent.path("tools").get(0).path("function").path("name").asText()).isEqualTo("submit_scope");
        assertThat(OLLAMA.requests().get(1).path("tools").size()).isGreaterThan(1);
        for (JsonNode request : OLLAMA.requests()) {
            assertThat(request.has("think")).isFalse();
            assertThat(request.path("options").path("num_ctx").asInt()).isEqualTo(16384);
            assertThat(request.path("keep_alive").asText()).isEqualTo("10m");
        }
    }

    // ---- INTENT without a forced tool call -------------------------------------------------------------

    @Test
    void plainTextIntentIsAskedAgainOnceAsACountedCallAndThenSucceeds() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(MockOllama.text("Sure! I will restock carrots.", 1400, 12), scope(1450), finish(1600));

        String id = begin(user);
        assertThat(await(id, "DONE")).isEqualTo("DONE");

        List<LlmCallRow> rows = rows(id);
        assertThat(rows).extracting(LlmCallRow::phase).containsExactly("INTENT", "INTENT", "AGENT");
        assertThat(number(row(id), "model_calls")).as("the re-ask is a counted call").isEqualTo(3);
        assertFreeAndLogged(rows);

        // The re-ask: the original request, the model's plain text as an assistant turn, then a short correction.
        JsonNode messages = OLLAMA.requests().get(1).path("messages");
        assertThat(messages).hasSize(4);   // system, user, assistant, user
        assertThat(messages.get(2).path("role").asText()).isEqualTo("assistant");
        assertThat(messages.get(2).path("content").asText()).isEqualTo("Sure! I will restock carrots.");
        assertThat(messages.get(3).path("role").asText()).isEqualTo("user");
        assertThat(messages.get(3).path("content").asText()).contains("submit_scope");
    }

    @Test
    void plainTextIntentTwiceFailsCleanlyAndNeverGuessesAScope() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(MockOllama.text("I would buy carrots, maybe 3.", 1400, 12),
                MockOllama.text("Carrots, about ten rupees.", 1450, 9));

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason").toString()).contains("did not submit a scope after a second try");
        assertThat(OLLAMA.requests()).as("no third request").hasSize(2);
        assertThat(rows(id)).extracting(LlmCallRow::phase).containsExactly("INTENT", "INTENT");
        assertThat(number(row(id), "model_calls")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id))
                .as("no scope was ever stored").isNull();
        assertFreeAndLogged(rows(id));
    }

    // ---- timeout -------------------------------------------------------------------------------------

    @Test
    void aTimedOutCallIsLoggedAtZeroCostAndTheRequestIsReallyStopped() throws Exception {
        limits.callTimeout(Duration.ofSeconds(1));
        User user = userWithMandate();
        OLLAMA.enqueue(Reply.hang());

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason").toString()).contains("1 seconds");
        // Ollama handles one request at a time: the connection must be closed, or the next call would wait behind it.
        assertThat(OLLAMA.awaitAbandoned(1, Duration.ofSeconds(5)))
                .as("the mock server saw the connection close").isTrue();

        List<LlmCallRow> rows = rows(id);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().timedOut()).isTrue();
        assertThat(rows.getFirst().outputTokens()).isEqualTo(1024);   // estimated at the most it could have written
        assertFreeAndLogged(rows);
        assertThat(number(row(id), "est_cost_micro_usd")).isZero();

        // The next task is served straight away.
        limits.reset();
        OLLAMA.enqueue(scope(1405), finish(1500));
        User other = newUser();
        assistantWithMandate(other, 1_000_000, 1_000_000, 1_000_000, List.of("vegetables"), true);
        String next = begin(other);
        assertThat(await(next, "DONE")).isEqualTo("DONE");
    }

    @Test
    void anUnreachableModelFailsWithAClearReasonNotAGenericOne() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(Reply.drop());

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo(
                io.github.elizabetheldhose.forensic.assistant.llm.LlmUnavailableException.REASON);
        assertThat(row(id).get("fail_reason").toString()).doesNotContain("Something went wrong");
        assertThat(llmCallRows(id)).as("nothing was answered, so nothing is logged").isZero();
    }

    @Test
    void aModelOllamaDoesNotHaveFailsWithTheCommandToPullIt() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(Reply.status(404));

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo("Ollama doesn't have model " + MODEL + ". Run: ollama pull " + MODEL);
    }

    // ---- context overflow ----------------------------------------------------------------------------

    @Test
    void aRequestThatCannotFitIsNotSentCountedOrLogged() throws Exception {
        limits.contextGuardTokens(1_100);   // 1 024 reply tokens leave room for only ~76 prompt tokens
        User user = userWithMandate();

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo(ContextWindowExceededException.REASON);
        assertThat(row(id).get("limit_kind")).as("not a safety cap").isNull();
        assertThat(OLLAMA.requests()).as("nothing was sent").isEmpty();
        assertThat(number(row(id), "model_calls")).isZero();
        assertThat(llmCallRows(id)).isZero();
    }

    @Test
    void aConversationThatGrowsTooLongStopsBeforeTheNextAgentCall() throws Exception {
        User user = userWithMandate();
        // The room runs out between the intent call and the first agent call.
        OLLAMA.enqueue(scope(1405).before(() -> limits.contextGuardTokens(1_100)), finish(1500));

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo(ContextWindowExceededException.REASON);
        assertThat(OLLAMA.requests()).as("only the intent call was sent").hasSize(1);
        assertThat(rows(id)).extracting(LlmCallRow::phase).containsExactly("INTENT");
        assertThat(number(row(id), "model_calls")).isEqualTo(1);
    }

    @Test
    void aReplyToAPromptAsLongAsTheWindowIsLoggedButNeverUsed() throws Exception {
        User user = userWithMandate();
        // The agent's answer asks to add to the cart, but Ollama reports a prompt that fills the window.
        OLLAMA.enqueue(scope(1405),
                MockOllama.toolCall("add_to_cart", "{\"slug\":\"carrot\",\"qty\":1}", 16_000, 25));

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo(LlmContextTruncatedException.REASON);
        assertThat(row(id).get("limit_kind")).isNull();
        List<LlmCallRow> rows = rows(id);
        assertThat(rows).extracting(LlmCallRow::phase).containsExactly("INTENT", "AGENT");
        assertThat(rows.getLast().inputTokens()).as("billed as reported").isEqualTo(16_000);
        assertFreeAndLogged(rows);
        assertThat(number(row(id), "tool_calls")).as("the tool call in that reply was not run").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_item", Long.class)).isZero();
    }

    @Test
    void aTruncatedIntentReplyIsNotUsedEither() throws Exception {
        User user = userWithMandate();
        OLLAMA.enqueue(scope(16_000));

        String id = begin(user);

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(row(id).get("fail_reason")).isEqualTo(LlmContextTruncatedException.REASON);
        assertThat(jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id))
                .as("a valid-looking scope from a possibly truncated prompt is not stored").isNull();
        assertThat(rows(id)).hasSize(1);
    }
}
