package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository;
import io.github.elizabetheldhose.forensic.support.RecordingSleeper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/** Shared setup for the safety-cap tests. Scripted model only; no real model call and no AWS. */
abstract class AssistantCapsTestBase extends AssistantTestSupport {
    static final String VEG = "[\"vegetables\"]";
    static final String CARROT = "[{\"name\":\"carrot\",\"quantity\":1}]";

    @Autowired protected AssistantRepository repository;
    @Autowired protected RecordingSleeper sleeper;

    @BeforeEach
    void resetSleeper() {
        sleeper.reset();
    }

    protected User userWithMandate() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("vegetables"), true);
        return user;
    }

    protected static String intentOk() {
        return intent("SPECIFIC_ITEMS", CARROT, VEG, 100_000);
    }

    /** One task row as the database holds it. */
    protected Map<String, Object> row(String taskId) {
        return jdbc.queryForMap("""
                SELECT state, limit_kind, limit_value, limit_observed, model_calls, payment_requests, tool_calls,
                       active_ms, running_since, fail_reason, input_tokens, output_tokens, est_cost_micro_usd
                FROM assistant_task WHERE id = ?::uuid""", taskId);
    }

    protected long number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    protected JsonNode ledgerPayload(User user, String type) throws Exception {
        List<String> payloads = jdbc.queryForList(
                "SELECT payload_json FROM ledger_entry WHERE user_id = ? AND type = ? ORDER BY seq", String.class,
                user.id(), type);
        org.assertj.core.api.Assertions.assertThat(payloads).as("ledger entries of type " + type).hasSize(1);
        return objectMapper.readTree(payloads.getFirst());
    }

    /** The task state flips first; its event and ledger entries follow a moment later. Wait for the last of them. */
    protected void awaitFinishedInLedger(User user) throws Exception {
        awaitCondition(() -> ledgerTypes(user).contains("TASK_FINISHED"), "TASK_FINISHED in the ledger");
    }

    protected long llmCallRows(String taskId) {
        return jdbc.queryForObject("SELECT count(*) FROM assistant_llm_call WHERE task_id = ?::uuid", Long.class, taskId);
    }

    /** A model call row written straight to the database (for the daily budget); seq is chosen high to never clash. */
    protected void insertCall(String taskId, String source, long costMicroUsd, Instant at) {
        int seq = 1000 + jdbc.queryForObject("SELECT count(*)::int FROM assistant_llm_call WHERE task_id = ?::uuid",
                Integer.class, taskId);
        jdbc.update("""
                INSERT INTO assistant_llm_call (task_id, seq, source, phase, provider, model_id, input_tokens,
                                                output_tokens, cost_micro_usd, created_at)
                VALUES (?::uuid, ?, ?, 'AGENT', 'scripted', 'scripted', 1, 1, ?, ?)""",
                taskId, seq, source, costMicroUsd, java.sql.Timestamp.from(at));
    }

    protected static UUID uuid(String id) {
        return UUID.fromString(id);
    }

    /** Waits on a latch without being cut short by an interrupt, like an HTTP call that ignores cancellation. */
    protected static void awaitUninterruptibly(CountDownLatch latch) {
        while (true) {
            try {
                latch.await();
                return;
            } catch (InterruptedException ignored) {
                // keep waiting
            }
        }
    }
}
