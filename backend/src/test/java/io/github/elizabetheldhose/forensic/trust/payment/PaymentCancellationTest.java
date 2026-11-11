package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Revoking a mandate or an agent cancels the payments that have NOT started (PENDING), in the same
 * transaction, and returns their budget. A payment that is EXECUTING or UNKNOWN may already exist at
 * the processor, so it is never cancelled and runs to its real outcome.
 */
class PaymentCancellationTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
    }

    private void revoke(String kind) throws Exception {
        if (kind.equals("mandate")) {
            userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
        } else {
            userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mandate", "agent"})
    void pendingPaymentsAreCancelledAndTheirBudgetReturnsToTheWeekTheyWereReservedIn(String kind) throws Exception {
        List<UUID> pending = approvedAttempts(2);
        LocalDate week = jdbc.queryForObject("SELECT reserved_period_start FROM payment_attempt WHERE id = ?",
                LocalDate.class, pending.getFirst());
        assertThat(spentIn(mandateId, week)).isEqualTo(2 * ONE_ITEM_TOTAL);

        revoke(kind);

        for (UUID attempt : pending) {
            assertThat(executionState(attempt)).isEqualTo("CANCELLED");
            assertThat(gateState(attempt)).as("the gate decision is history").isEqualTo("APPROVED");
            assertThat(outboxStatus(attempt)).isEqualTo("DONE");
            assertThat(paymentLedger(user, attempt)).containsExactly("PAYMENT_CANCELLED");
        }
        assertThat(spentIn(mandateId, week)).as("budget returned").isZero();
        assertThat(executor.pollOnce()).as("nothing left to pay").isZero();
        assertThat(processorCharges()).isEmpty();

        String reason = jdbc.queryForObject("SELECT payload_json FROM ledger_entry WHERE type = 'PAYMENT_CANCELLED' "
                + "ORDER BY seq LIMIT 1", String.class);
        assertThat(reason).contains(kind.equals("mandate") ? "MANDATE_REVOKED" : "AGENT_REVOKED")
                .contains("\"releasedPaise\":" + ONE_ITEM_TOTAL);
        assertLedgerChainValid(user);

        JsonNode payments = userGet(user, "/api/trust/payments");
        assertThat(payments).hasSize(2);
        assertThat(payments.get(0).get("executionState").asText()).isEqualTo("CANCELLED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mandate", "agent"})
    void executingAndUnknownPaymentsAreNeverCancelled(String kind) throws Exception {
        UUID executing = approvedAttempt();
        freezeClock();
        claims.claimNext(false).orElseThrow(); // claimed, the executor is "in the middle of" it
        UUID unknown = approvedAttempt();
        fault("ERROR_500_NO_CHARGE", false);
        executor.pollOnce(); // the claimed one is leased and skipped; this one becomes UNKNOWN
        UUID pending = approvedAttempt();
        assertThat(executionState(executing)).isEqualTo("EXECUTING");
        assertThat(executionState(unknown)).isEqualTo("UNKNOWN");
        assertThat(executionState(pending)).isEqualTo("PENDING");
        assertThat(spent(mandateId)).isEqualTo(3 * ONE_ITEM_TOTAL);

        revoke(kind);

        assertThat(executionState(pending)).as("only the one that had not started").isEqualTo("CANCELLED");
        assertThat(executionState(executing)).isEqualTo("EXECUTING");
        assertThat(executionState(unknown)).isEqualTo("UNKNOWN");
        assertThat(outboxStatus(executing)).isEqualTo("PENDING");
        assertThat(outboxStatus(unknown)).isEqualTo("PENDING");
        assertThat(spent(mandateId)).as("only the cancelled one was returned").isEqualTo(2 * ONE_ITEM_TOTAL);

        // The two that were already under way run to their real outcome.
        clearFault();
        advance(Duration.ofSeconds(31));
        assertThat(settle(5)).isPositive();

        assertThat(executionState(executing)).isEqualTo("SUCCEEDED");
        assertThat(executionState(unknown)).isEqualTo("SUCCEEDED");
        assertThat(executionState(pending)).isEqualTo("CANCELLED");
        assertThat(processorCharges()).hasSize(2);
        assertThat(chargesFor(pending)).isEmpty();
        assertThat(spent(mandateId)).isEqualTo(2 * ONE_ITEM_TOTAL);
        assertLedgerChainValid(user);
    }
}
