package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
 *
 * <p>A user has at most one unresolved payment, so a mandate or an agent never has two payments in different states
 * to revoke at once; each state is checked on its own payment.</p>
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
    void aPendingPaymentIsCancelledAndItsBudgetReturnsToTheWeekItWasReservedIn(String kind) throws Exception {
        List<UUID> pending = List.of(approvedAttempt());
        LocalDate week = jdbc.queryForObject("SELECT reserved_period_start FROM payment_attempt WHERE id = ?",
                LocalDate.class, pending.getFirst());
        assertThat(spentIn(mandateId, week)).isEqualTo(ONE_ITEM_TOTAL);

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
        assertThat(payments).hasSize(1);
        assertThat(payments.get(0).get("executionState").asText()).isEqualTo("CANCELLED");
    }

    @ParameterizedTest
    @CsvSource({"mandate,EXECUTING", "mandate,UNKNOWN", "agent,EXECUTING", "agent,UNKNOWN"})
    void anExecutingOrUnknownPaymentIsNeverCancelled(String kind, String state) throws Exception {
        UUID payment = approvedAttempt();
        freezeClock();
        if (state.equals("EXECUTING")) {
            claims.claimNext(false).orElseThrow(); // claimed, the executor is "in the middle of" it
        } else {
            fault("ERROR_500_NO_CHARGE", false);
            executor.pollOnce(); // the first answer is a 500 without a charge: UNKNOWN
        }
        assertThat(executionState(payment)).isEqualTo(state);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);

        revoke(kind);

        assertThat(executionState(payment)).as("a charge may already exist, so it is not cancelled").isEqualTo(state);
        assertThat(outboxStatus(payment)).isEqualTo("PENDING");
        assertThat(spent(mandateId)).as("nothing was returned").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user, payment)).doesNotContain("PAYMENT_CANCELLED");

        // It runs to its real outcome.
        clearFault();
        advance(Duration.ofSeconds(31));
        assertThat(settle(5)).isPositive();

        assertThat(executionState(payment)).isEqualTo("SUCCEEDED");
        assertThat(processorCharges()).hasSize(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        assertLedgerChainValid(user);
    }
}
