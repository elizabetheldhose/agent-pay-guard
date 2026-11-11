package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The outbox row is written with the approval, in both approval paths, and only for approvals. */
class PaymentOutboxTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(1_000_000);
    }

    @Test
    void theGatePathWritesTheOutboxRowAndTheReservedWeekWithTheApproval() throws Exception {
        UUID attempt = approvedAttempt();

        assertThat(gateState(attempt)).isEqualTo("APPROVED");
        assertThat(executionState(attempt)).isEqualTo("PENDING");
        assertThat(outboxStatus(attempt)).isEqualTo("PENDING");
        assertThat(processorKey(attempt)).isNotNull();
        assertThat(tries(attempt)).isZero();
        assertThat(jdbc.queryForObject("SELECT lease_until IS NULL FROM payment_outbox WHERE attempt_id = ?",
                Boolean.class, attempt)).isTrue();
        assertThat(jdbc.queryForObject("SELECT reserved_period_start FROM payment_attempt WHERE id = ?",
                LocalDate.class, attempt)).isEqualTo(IstWeek.periodStart(clock.instant()));
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void theUserApprovalPathWritesTheOutboxRowToo() throws Exception {
        TestAgent asker = registerAgent(user, "Asking helper");
        String askMandate = approveMandate(user, asker, 100_000, 100_000, 5_000, List.of("vegetables"),
                List.of(limelyFreshId()), true).get("id").asText();
        JsonNode waiting = decide(asker, attemptFor(askMandate, snapshot(asker)));
        assertDecision(waiting, "NEEDS_USER", "ASK_ABOVE");
        UUID attempt = UUID.fromString(waiting.get("attemptId").asText());
        assertThat(executionState(attempt)).as("nothing to pay before the user decides").isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE attempt_id = ?", Long.class, attempt))
                .isZero();

        JsonNode approved = userPost(user, "/api/trust/attempts/" + attempt + "/approve", 200);
        assertThat(approved.get("state").asText()).isEqualTo("APPROVED");

        assertThat(executionState(attempt)).isEqualTo("PENDING");
        assertThat(outboxStatus(attempt)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT reserved_period_start FROM payment_attempt WHERE id = ?",
                LocalDate.class, attempt)).isEqualTo(IstWeek.periodStart(clock.instant()));

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(spent(askMandate)).isEqualTo(ONE_ITEM_TOTAL);
        assertLedgerChainValid(user);
    }

    @Test
    void rejectedAndDeclinedAttemptsNeverReachTheOutbox() throws Exception {
        JsonNode rejected = decide(agent, attemptFor(mandateId, snapshot(agent)).withAmount(1));
        assertDecision(rejected, "REJECTED", "PRICE_MISMATCH");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT execution_state FROM payment_attempt", String.class)).isNull();
        assertThat(executor.pollOnce()).isZero();
    }

    @Test
    void aReplayOfTheSameKeyStillAnswersApprovedAfterThePaymentSucceeded() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        JsonNode first = objectMapper.readTree(submit(agent, "key-contract-1", attempt).body());
        assertDecision(first, "APPROVED", null);
        executor.pollOnce();
        UUID id = UUID.fromString(first.get("attemptId").asText());
        assertThat(executionState(id)).isEqualTo("SUCCEEDED");

        HttpResponse<String> again = submit(agent, "key-contract-1", attempt);

        assertThat(again.statusCode()).isEqualTo(200);
        JsonNode second = objectMapper.readTree(again.body());
        assertThat(second.get("attemptId").asText()).isEqualTo(id.toString());
        assertDecision(second, "APPROVED", null); // the existing API contract is unchanged
        assertThat(second.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("attemptId", "state", "failedCheck", "reason", "remainingThisWeekPaise");
        assertThat(attemptCount()).isEqualTo(1);
        assertThat(processorCharges()).hasSize(1);
    }

    @Test
    void theProcessorKeyCanNeverChangeAndEachAttemptHasExactlyOneOutboxRow() throws Exception {
        UUID attempt = approvedAttempt();

        assertThatThrownBy(() -> jdbc.update("UPDATE payment_outbox SET processor_key = gen_random_uuid() "
                + "WHERE attempt_id = ?", attempt)).isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("processor_key never changes");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payment_outbox (attempt_id, processor_key, status, "
                + "next_run_at, created_at) VALUES (?, gen_random_uuid(), 'PENDING', now(), now())", attempt))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void theDatabaseRefusesAnApprovedAttemptThatWasNeverQueuedForPayment() throws Exception {
        JsonNode rejected = decide(agent, attemptFor(mandateId, snapshot(agent)).withAmount(1));
        UUID attempt = UUID.fromString(rejected.get("attemptId").asText());

        assertThatThrownBy(() -> jdbc.update("UPDATE payment_attempt SET state = 'APPROVED' WHERE id = ?", attempt))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("inconsistent");
        assertThat(gateState(attempt)).isEqualTo("REJECTED");
    }
}
