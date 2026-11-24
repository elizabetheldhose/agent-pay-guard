package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * One unresolved payment per user (V12). Unresolved means APPROVED with execution state PENDING, EXECUTING, UNKNOWN
 * or MANUAL_REVIEW; SUCCEEDED, FAILED and CANCELLED are final; a NEEDS_USER attempt is not a payment yet.
 */
class UnresolvedPaymentGateTest extends PaymentTestSupport {
    private static final String MESSAGE = "Your previous payment is still being confirmed.";

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
    }

    private JsonNode nextPayment() throws Exception {
        return decide(agent, attemptFor(mandateId, snapshot(agent)));
    }

    private void assertInProgress(JsonNode decision) {
        assertDecision(decision, "REJECTED", "PAYMENT_IN_PROGRESS");
        assertThat(decision.get("reason").asText()).isEqualTo(MESSAGE);
    }

    /** A second agent whose every payment asks the user first (NEEDS_USER, ASK_ABOVE); its mandate id goes in out[0]. */
    private TestAgent askingAgent(String[] out) throws Exception {
        TestAgent asking = registerAgent(user, "Asking helper");
        out[0] = approveMandate(user, asking, 1_000_000, 1_000_000, 1_000, List.of("vegetables"),
                List.of(limelyFreshId()), true).get("id").asText();
        return asking;
    }

    // ---- Which states block -----------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "EXECUTING", "UNKNOWN", "MANUAL_REVIEW"})
    void everyUnresolvedStateRejectsTheNextPaymentWithAStoredDecisionAndReservesNothing(String state) throws Exception {
        UUID first = approvedAttempt();
        switch (state) {
            case "EXECUTING" -> claims.claimNext(false).orElseThrow();
            case "UNKNOWN" -> {
                fault("ERROR_500_NO_CHARGE", false);
                executor.pollOnce();
            }
            case "MANUAL_REVIEW" -> driveToManualReview(first);
            default -> { }
        }
        assertThat(executionState(first)).isEqualTo(state);
        long before = attemptCount();

        JsonNode second = nextPayment();

        assertInProgress(second);
        assertThat(attemptCount()).as("the rejection is stored as an attempt").isEqualTo(before + 1);
        assertThat(spent(mandateId)).as("nothing more is reserved").isEqualTo(ONE_ITEM_TOTAL);
        String payload = jdbc.queryForObject("SELECT payload_json FROM ledger_entry WHERE payload_json LIKE ?",
                String.class, "%" + second.get("attemptId").asText() + "%");
        assertThat(payload).contains("{\"check\":\"PAYMENT_IN_PROGRESS\",\"result\":\"FAIL\"}")
                .contains("\"failedCheck\":\"PAYMENT_IN_PROGRESS\"").contains("\"state\":\"REJECTED\"");
        assertLedgerChainValid(user);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCEEDED", "FAILED", "CANCELLED"})
    void everyFinalStateLetsTheNextPaymentThrough(String state) throws Exception {
        UUID first = approvedAttempt();
        TestAgent nextAgent = agent;
        String nextMandate = mandateId;
        switch (state) {
            case "SUCCEEDED" -> settlePayments();
            case "FAILED" -> {
                fault("DECLINE", false);
                executor.pollOnce();
            }
            default -> {
                userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
                nextAgent = registerAgent(user, "Second helper");
                nextMandate = simpleMandate(user, nextAgent, 5_000_000);
            }
        }
        assertThat(executionState(first)).isEqualTo(state);
        ensureInCart(user, "carrot", 1);

        assertDecision(decide(nextAgent, attemptFor(nextMandate, snapshot(nextAgent))), "APPROVED", null);
    }

    @Test
    void theRuleIsPerUserAcrossMandatesAndAgents() throws Exception {
        approvedAttempt();
        TestAgent other = registerAgent(user, "Second helper");
        String otherMandate = simpleMandate(user, other, 5_000_000);

        assertInProgress(decide(other, attemptFor(otherMandate, snapshot(other))));
        assertThat(spent(otherMandate)).isZero();
    }

    @Test
    void anotherUsersPaymentIsNeverBlocked() throws Exception {
        approvedAttempt();
        Payer stranger = newPayer();

        assertDecision(decide(stranger.agent(), attemptFor(stranger.mandateId(), snapshot(stranger.agent()))),
                "APPROVED", null);
    }

    @Test
    void aNeedsUserAttemptDoesNotBlockAndDoesNotCountAsUnresolved() throws Exception {
        String[] asking = new String[1];
        TestAgent askingAgent = askingAgent(asking);
        JsonNode needsUser = decide(askingAgent, attemptFor(asking[0], snapshot(askingAgent)));
        assertDecision(needsUser, "NEEDS_USER", "ASK_ABOVE");

        assertDecision(nextPayment(), "APPROVED", null);
    }

    @Test
    void theSameRequestSentAgainGetsTheSameStoredAnswer() throws Exception {
        approvedAttempt();
        Attempt attempt = attemptFor(mandateId, snapshot(agent));

        HttpResponse<String> first = submit(agent, "key-same-request-1", attempt);
        HttpResponse<String> again = submit(agent, "key-same-request-1", attempt);

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(again.body())).isEqualTo(objectMapper.readTree(first.body()));
        assertInProgress(objectMapper.readTree(first.body()));
    }

    // ---- Approving a NEEDS_USER attempt -----------------------------------------------------

    @Test
    void approvingANeedsUserAttemptIsRefusedWhileAnotherPaymentIsUnresolvedAndWorksAfterwards() throws Exception {
        String[] asking = new String[1];
        TestAgent askingAgent = askingAgent(asking);
        JsonNode needsUser = decide(askingAgent, attemptFor(asking[0], snapshot(askingAgent)));
        assertDecision(needsUser, "NEEDS_USER", "ASK_ABOVE");
        String waiting = needsUser.get("attemptId").asText();
        assertDecision(nextPayment(), "APPROVED", null); // unresolved from here

        JsonNode refused = userPost(user, "/api/trust/attempts/" + waiting + "/approve", 409);

        assertThat(refused.get("code").asText()).isEqualTo("payment_in_progress");
        assertThat(refused.get("detail").asText()).isEqualTo(MESSAGE);
        assertThat(gateState(UUID.fromString(waiting))).as("still waiting for the user").isEqualTo("NEEDS_USER");
        assertThat(spent(asking[0])).isZero();

        settlePayments();
        assertDecision(userPost(user, "/api/trust/attempts/" + waiting + "/approve", 200), "APPROVED", null);
    }

    @Test
    void twoApprovalsRacingStartOnePaymentAndRefuseTheOther() throws Exception {
        String[] asking = new String[1];
        TestAgent askingAgent = askingAgent(asking);
        List<String> waiting = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            JsonNode needsUser = decide(askingAgent, attemptFor(asking[0], snapshot(askingAgent)));
            assertDecision(needsUser, "NEEDS_USER", "ASK_ABOVE");
            waiting.add(needsUser.get("attemptId").asText());
        }

        List<Callable<MvcResult>> approvals = new ArrayList<>();
        for (String id : waiting) {
            approvals.add(() -> mockMvc.perform(post("/api/trust/attempts/" + id + "/approve")
                    .cookie(cookie(user.token())).contentType(MediaType.APPLICATION_JSON)).andReturn());
        }
        List<MvcResult> results = runConcurrently(approvals);

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(200, 409);
        for (MvcResult result : results) {
            if (result.getResponse().getStatus() == 409) {
                assertThat(json(result).get("code").asText()).isEqualTo("payment_in_progress");
            }
        }
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM payment_attempt WHERE user_id = ? AND state = 'APPROVED'
                  AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW')
                """, Long.class, user.id())).isEqualTo(1);
        assertThat(spent(asking[0])).isEqualTo(ONE_ITEM_TOTAL);
    }

    // ---- The database is the guarantee ------------------------------------------------------

    @Test
    void theDatabaseItselfRefusesASecondUnresolvedPayment() throws Exception {
        String[] asking = new String[1];
        TestAgent askingAgent = askingAgent(asking);
        JsonNode needsUser = decide(askingAgent, attemptFor(asking[0], snapshot(askingAgent)));
        assertDecision(needsUser, "NEEDS_USER", "ASK_ABOVE");
        String waiting = needsUser.get("attemptId").asText();
        approvedAttempt();

        assertThatThrownBy(() -> jdbc.update("""
                UPDATE payment_attempt SET state = 'APPROVED', execution_state = 'PENDING', reserved_period_start = ?
                WHERE id = ?::uuid
                """, IstWeek.periodStart(clock.instant()), waiting))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(e -> assertThat(UnresolvedPayments.isViolation(e)).isTrue());
    }

    @Test
    void aMigrationOverDuplicatesFailsWithAReadableMessageAndChangesNothing() throws Exception {
        String[] asking = new String[1];
        TestAgent askingAgent = askingAgent(asking);
        JsonNode needsUser = decide(askingAgent, attemptFor(asking[0], snapshot(askingAgent)));
        assertDecision(needsUser, "NEEDS_USER", "ASK_ABOVE");
        UUID waiting = UUID.fromString(needsUser.get("attemptId").asText());
        approvedAttempt();
        String migration;
        try (InputStream in = getClass().getResourceAsStream("/db/migration/V12__one_unresolved_payment_per_user.sql")) {
            migration = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String preflight = migration.substring(migration.indexOf("DO $$"),
                migration.indexOf("END $$;") + "END $$".length());

        try {
            // Rebuild the situation an old database could be in: two unresolved payments, no index yet.
            jdbc.execute("DROP INDEX uq_payment_attempt_user_unresolved");
            jdbc.update("INSERT INTO payment_outbox (attempt_id, processor_key, status, next_run_at, created_at) "
                    + "VALUES (?, gen_random_uuid(), 'DONE', now(), now())", waiting);
            jdbc.update("""
                    UPDATE payment_attempt SET state = 'APPROVED', execution_state = 'MANUAL_REVIEW',
                                               reserved_period_start = ?
                    WHERE id = ?
                    """, IstWeek.periodStart(clock.instant()), waiting);

            assertThatThrownBy(() -> jdbc.execute(preflight))
                    .hasMessageContaining("V12: users with more than one unresolved payment")
                    .hasMessageContaining("user " + user.id() + " has 2");
            assertThat(executionState(waiting)).as("nothing was changed").isEqualTo("MANUAL_REVIEW");
        } finally {
            jdbc.update("UPDATE payment_attempt SET execution_state = 'FAILED' WHERE id = ?", waiting);
            jdbc.execute("CREATE UNIQUE INDEX uq_payment_attempt_user_unresolved ON payment_attempt (user_id) "
                    + "WHERE state = 'APPROVED' AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW')");
        }
    }

    // ---- A payment stuck in review ----------------------------------------------------------

    @Test
    void settlingAManualReviewPaymentThroughTheAppUnblocksTheUser() throws Exception {
        UUID stuck = approvedAttempt();
        driveToManualReview(stuck);
        assertInProgress(nextPayment());

        manualResolve.enable();
        MvcResult resolved = mockMvc.perform(post("/api/trust/payments/" + stuck + "/resolve")
                .cookie(cookie(user.token())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"result\":\"FAILED\",\"note\":\"processor shows no charge\"}")).andReturn();
        assertThat(resolved.getResponse().getStatus()).isEqualTo(200);

        assertDecision(nextPayment(), "APPROVED", null);
    }
}
