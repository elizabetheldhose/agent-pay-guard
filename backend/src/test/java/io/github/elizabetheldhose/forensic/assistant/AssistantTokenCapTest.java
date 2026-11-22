package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.LlmCallRow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The token cap, with a cap of 1 token so that the very first call already reaches it. Scripted model only. */
class AssistantTokenCapTest extends AssistantCapsTestBase {
    @org.junit.jupiter.api.BeforeEach
    void capAtOneToken() {
        limits.maxTotalTokens(1);
    }

    @Test
    void theTaskStopsBeforeTheNextCallOnceUsageReachesTheCap() throws Exception {
        User user = userWithMandate();
        String id = startTask(user, script(intentOk(), call("get_cart", "{}"), call("finish", "{\"summary\":\"ok\"}")))
                .get("id").asText();

        assertThat(await(id, "STOPPED_LIMIT")).isEqualTo("STOPPED_LIMIT");
        awaitFinishedInLedger(user);
        // Usage was 0 before the intent call, so it was allowed, and overshot the cap by itself: one call of
        // overshoot is accepted. The agent's first call is the one that is not made.
        List<LlmCallRow> calls = repository.llmCalls(uuid(id));
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst().phase()).isEqualTo("INTENT");
        long used = calls.getFirst().inputTokens() + calls.getFirst().outputTokens();
        assertThat(used).isGreaterThan(1);

        Map<String, Object> task = row(id);
        assertThat(number(task, "model_calls")).isEqualTo(1);
        assertThat(number(task, "tool_calls")).isZero();
        assertThat(task.get("limit_kind")).isEqualTo("TOKENS");
        assertThat(number(task, "limit_value")).isEqualTo(1);
        assertThat(number(task, "limit_observed")).isEqualTo(used);

        JsonNode dto = task(user, id);
        assertThat(dto.get("state").asText()).isEqualTo("STOPPED_LIMIT");
        assertThat(dto.get("limit").get("kind").asText()).isEqualTo("TOKENS");
        assertThat(dto.get("limit").get("unit").asText()).isEqualTo("tokens");

        JsonNode entry = ledgerPayload(user, "ASSISTANT_LIMIT_REACHED");
        assertThat(entry.get("limit").asText()).isEqualTo("TOKENS");
        assertThat(entry.get("limitValue").asLong()).isEqualTo(1);
        assertThat(entry.get("observed").asLong()).isEqualTo(used);
        assertLedgerValid(user);
    }
}
