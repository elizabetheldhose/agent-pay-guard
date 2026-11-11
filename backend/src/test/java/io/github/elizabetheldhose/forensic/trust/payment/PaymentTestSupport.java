package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.trust.TrustTestSupport;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Helpers for payment execution tests. Time is driven by the test clock: leases and backoff use the
 * application {@code Clock}, so a test "waits" by moving it. The processor timeouts are real time
 * (1 s in tests), so a timeout fault costs about a second.
 */
public abstract class PaymentTestSupport extends TrustTestSupport {
    @Autowired protected PaymentExecutor executor;
    @Autowired protected PaymentClaimService claims;
    @Autowired protected PaymentResultService results;

    protected User user;
    protected TestAgent agent;
    protected String mandateId;

    /** A user, an agent and a generous mandate; the cart holds one 10000-paise item (total 13900). */
    protected void setUpUserAndMandate(long weekly) throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        user = newUser();
        agent = registerAgent(user, "Grocery helper");
        mandateId = simpleMandate(user, agent, weekly);
        addItem(user.token(), "carrot", 1);
    }

    /** Pins the clock at its current value, so a test controls time exactly. */
    protected Instant freezeClock() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        clock.set(now);
        return now;
    }

    protected Instant advance(Duration duration) {
        Instant next = clock.instant().plus(duration);
        clock.set(next);
        return next;
    }

    /** One APPROVED attempt through the real gate; returns its id. The payment is PENDING. */
    protected UUID approvedAttempt() throws Exception {
        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(decision, "APPROVED", null);
        return UUID.fromString(decision.get("attemptId").asText());
    }

    protected List<UUID> approvedAttempts(int count) throws Exception {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(approvedAttempt());
        }
        return ids;
    }

    // ---- What the database says ------------------------------------------------------------

    protected String executionState(UUID attemptId) {
        return jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = ?", String.class, attemptId);
    }

    protected String gateState(UUID attemptId) {
        return jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?", String.class, attemptId);
    }

    protected String outboxStatus(UUID attemptId) {
        return jdbc.queryForObject("SELECT status FROM payment_outbox WHERE attempt_id = ?", String.class, attemptId);
    }

    protected int tries(UUID attemptId) {
        return jdbc.queryForObject("SELECT tries FROM payment_outbox WHERE attempt_id = ?", Integer.class, attemptId);
    }

    protected UUID processorKey(UUID attemptId) {
        return jdbc.queryForObject("SELECT processor_key FROM payment_outbox WHERE attempt_id = ?", UUID.class,
                attemptId);
    }

    protected long spentIn(String mandate, java.time.LocalDate week) {
        return jdbc.queryForList("SELECT spent_paise FROM mandate_period WHERE mandate_id = ?::uuid AND period_start = ?",
                Long.class, mandate, week).stream().findFirst().orElse(0L);
    }

    /** Ledger entry types of one user in chain order, PAYMENT_* only. */
    protected List<String> paymentLedger(User who) {
        return jdbc.queryForList("SELECT type FROM ledger_entry WHERE user_id = ? AND type LIKE 'PAYMENT_%' ORDER BY seq",
                String.class, who.id());
    }

    protected List<String> paymentLedger(User who, UUID attemptId) {
        return jdbc.queryForList("""
                        SELECT type FROM ledger_entry WHERE user_id = ? AND type LIKE 'PAYMENT_%'
                          AND payload_json LIKE ? ORDER BY seq
                        """, String.class, who.id(), "%\"attemptId\":\"" + attemptId + "\"%");
    }

    protected void assertLedgerChainValid(User who) throws Exception {
        JsonNode verification = userGet(who, "/api/trust/ledger/verify");
        assertThat(verification.get("valid").asBoolean()).as(verification.toString()).isTrue();
    }

    // ---- What the (fake) processor holds ---------------------------------------------------

    protected record ProcessorCharge(UUID key, String status, int requestCount) {}

    protected List<ProcessorCharge> processorCharges() {
        return jdbc.query("SELECT key, status, request_count FROM fake_processor.charge ORDER BY created_at, key",
                (rs, n) -> new ProcessorCharge(rs.getObject("key", UUID.class), rs.getString("status"),
                        rs.getInt("request_count")));
    }

    protected List<ProcessorCharge> chargesFor(UUID attemptId) {
        UUID key = processorKey(attemptId);
        return processorCharges().stream().filter(c -> c.key().equals(key)).toList();
    }

    protected long succeededChargesFor(UUID attemptId) {
        return chargesFor(attemptId).stream().filter(c -> "SUCCEEDED".equals(c.status())).count();
    }

    /** Sets the fake processor's fault over HTTP, exactly as the dev-agent CLI does. */
    protected void fault(String mode, boolean sticky) throws Exception {
        HttpResponse<String> response = http.send(agentRequest("/fake-processor/faults")
                .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"" + mode + "\",\"sticky\":" + sticky + "}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    protected void clearFault() throws Exception {
        HttpResponse<String> response = http.send(agentRequest("/fake-processor/faults").DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
    }

    // ---- Driving the executor --------------------------------------------------------------

    /**
     * Polls and moves the clock until every outbox row is DONE (or the rounds run out). Each round
     * advances past the longest backoff and any lease, so everything that is waiting is due.
     */
    protected int settle(int maxRounds) {
        for (int round = 1; round <= maxRounds; round++) {
            executor.pollOnce();
            if (jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE status = 'PENDING'", Long.class) == 0) {
                return round;
            }
            advance(Duration.ofSeconds(61));
        }
        return -1;
    }
}
