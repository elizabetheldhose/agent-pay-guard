package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

class GateConcurrencyTest extends TrustTestSupport {

    @Test
    void twentyParallelAttemptsNeverExceedTheWeeklyLimit() throws Exception {
        product("carrot", "Carrot", 10_000, null, 500, true);
        User user = newUser();
        TestAgent agent = registerAgent(user, "Grocery helper");
        long weekly = ONE_ITEM_TOTAL * 7 + 5_000; // room for 7, not 8
        String mandateId = simpleMandate(user, agent, weekly);
        addItem(user.token(), "carrot", 1);
        List<Attempt> attempts = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            attempts.add(attemptFor(mandateId, snapshot(agent)));
        }

        List<Callable<JsonNode>> tasks = new ArrayList<>();
        for (Attempt attempt : attempts) {
            tasks.add(() -> decide(agent, attempt));
        }
        List<JsonNode> decisions = runConcurrently(tasks);

        long approved = decisions.stream().filter(d -> "APPROVED".equals(d.get("state").asText())).count();
        long weeklyRejections = decisions.stream()
                .filter(d -> "WEEKLY_LIMIT".equals(d.get("failedCheck").asText(null))).count();
        Long approvedSum = jdbc.queryForObject(
                "SELECT coalesce(sum(amount_paise), 0) FROM payment_attempt WHERE state = 'APPROVED'", Long.class);
        assertThat(approvedSum).isLessThanOrEqualTo(weekly);
        assertThat(approved).isEqualTo(7);
        assertThat(weeklyRejections).isEqualTo(13);
        assertThat(spent(mandateId)).isEqualTo(approvedSum);
        assertThat(userGet(user, "/api/trust/ledger/verify").get("valid").asBoolean()).isTrue();
        assertThat(decisions.stream().map(d -> UUID.fromString(d.get("attemptId").asText())).distinct().count())
                .isEqualTo(20);
    }
}
