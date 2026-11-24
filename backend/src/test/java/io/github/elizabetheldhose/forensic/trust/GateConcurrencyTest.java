package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

class GateConcurrencyTest extends TrustTestSupport {

    /**
     * A user can have only one unresolved payment, so 20 attempts racing for one weekly budget (room for 7) approve
     * exactly one; the other 19 get the stored PAYMENT_IN_PROGRESS rejection (never a 409/500: the request that loses
     * the race at the database index is run again and rejected cleanly). The weekly limit itself is covered by the
     * sequential tests in GateChecksIntegrationTest and MandateLifecycleTest.
     */
    @Test
    void twentyParallelAttemptsFromOneUserApproveExactlyOneAndTheRestAreInProgress() throws Exception {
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
        long inProgress = decisions.stream()
                .filter(d -> "PAYMENT_IN_PROGRESS".equals(d.get("failedCheck").asText(null))).count();
        assertThat(approved).isEqualTo(1);
        assertThat(inProgress).isEqualTo(19);
        decisions.stream().filter(d -> !"APPROVED".equals(d.get("state").asText())).forEach(d -> {
            assertThat(d.get("state").asText()).isEqualTo("REJECTED");
            assertThat(d.get("reason").asText()).isEqualTo("Your previous payment is still being confirmed.");
        });
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM payment_attempt WHERE user_id = ? AND state = 'APPROVED'
                  AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW')
                """, Long.class, user.id())).isEqualTo(1);
        assertThat(spent(mandateId)).as("only the winner reserved budget").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(attemptCount()).as("every request left exactly one stored decision").isEqualTo(20);
        assertThat(userGet(user, "/api/trust/ledger/verify").get("valid").asBoolean()).isTrue();
        assertThat(decisions.stream().map(d -> UUID.fromString(d.get("attemptId").asText())).distinct().count())
                .isEqualTo(20);
    }
}
