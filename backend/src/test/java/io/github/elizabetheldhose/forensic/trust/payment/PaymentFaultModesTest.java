package io.github.elizabetheldhose.forensic.trust.payment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every fault mode of the fake processor ends in the right final state with AT MOST ONE charge for
 * the payment's key. The processor is reached over real HTTP; only time is simulated.
 */
class PaymentFaultModesTest extends PaymentTestSupport {
    private UUID attempt;

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(1_000_000);
        attempt = approvedAttempt();
        freezeClock();
    }

    @Test
    void anApprovedPaymentIsPaidOnceAndTheGateDecisionStaysApproved() throws Exception {
        assertThat(executionState(attempt)).isEqualTo("PENDING");

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(gateState(attempt)).as("the gate's decision never changes").isEqualTo("APPROVED");
        assertThat(outboxStatus(attempt)).isEqualTo("DONE");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(chargesFor(attempt).getFirst().status()).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt).getFirst().requestCount()).isEqualTo(1);
        assertThat(spent(mandateId)).as("the reservation becomes the spend").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_SUCCEEDED", "PAYMENT_CART_CLEARED");
        assertLedgerChainValid(user);

        assertThat(executor.pollOnce()).as("nothing is left to do").isZero();
        assertThat(chargesFor(attempt)).hasSize(1);
    }

    @Test
    void declineFailsThePaymentAndReturnsTheBudget() throws Exception {
        fault("DECLINE", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(outboxStatus(attempt)).isEqualTo("DONE");
        assertThat(spent(mandateId)).as("budget returned").isZero();
        assertThat(succeededChargesFor(attempt)).isZero();
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_FAILED");
        assertLedgerChainValid(user);
    }

    @Test
    void timeoutWithoutChargeIsUnknownNeverFailedThenTheChargeIsSentAgainWithTheSameKey() throws Exception {
        fault("TIMEOUT_NO_CHARGE", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).as("a timeout is never FAILED").isEqualTo("UNKNOWN");
        assertThat(spent(mandateId)).as("the reservation is kept").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(chargesFor(attempt)).isEmpty();
        assertThat(tries(attempt)).isEqualTo(1);

        assertThat(executor.pollOnce()).as("backoff: not due yet").isZero();
        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(chargesFor(attempt).getFirst().requestCount()).as("the first request never reached the store")
                .isEqualTo(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_UNKNOWN", "PAYMENT_RECONCILED",
                "PAYMENT_CART_CLEARED");
        assertLedgerChainValid(user);
    }

    @Test
    void chargeThenTimeoutIsReconciledByAStatusQueryWithoutChargingAgain() throws Exception {
        fault("CHARGE_THEN_TIMEOUT", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        assertThat(succeededChargesFor(attempt)).as("the money did move").isEqualTo(1);

        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(chargesFor(attempt).getFirst().requestCount()).as("found by query, never re-sent").isEqualTo(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_UNKNOWN", "PAYMENT_RECONCILED",
                "PAYMENT_CART_CLEARED");
    }

    @Test
    void serverErrorAfterTheChargeIsReconciledToSucceeded() throws Exception {
        fault("ERROR_500_AFTER_CHARGE", false);

        executor.pollOnce();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        assertThat(succeededChargesFor(attempt)).isEqualTo(1);

        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(chargesFor(attempt).getFirst().requestCount()).isEqualTo(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void serverErrorWithoutChargeIsUnknownThenSentAgainWithTheSameKey() throws Exception {
        fault("ERROR_500_NO_CHARGE", false);

        executor.pollOnce();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        assertThat(chargesFor(attempt)).isEmpty();

        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void aSlowButAnsweringProcessorIsJustASuccess() throws Exception {
        fault("SLOW", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(tries(attempt)).isZero();
    }

    @Test
    void aDeclineAfterAnUnknownRoundIsReconciledToFailedAndTheBudgetReturns() throws Exception {
        fault("ERROR_500_NO_CHARGE", false);
        executor.pollOnce();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");

        fault("DECLINE", false);
        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(spent(mandateId)).isZero();
        assertThat(succeededChargesFor(attempt)).isZero();
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_UNKNOWN", "PAYMENT_RECONCILED");
        assertThat(cartQty(user, "carrot")).as("not paid, so the cart is kept").isEqualTo(1);
        assertLedgerChainValid(user);
    }

    @Test
    void theProcessorKeyNeverChangesAndIsWhatTheProcessorSees() throws Exception {
        UUID key = processorKey(attempt);
        fault("ERROR_500_AFTER_CHARGE", false);
        executor.pollOnce();
        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(processorKey(attempt)).isEqualTo(key);
        assertThat(processorCharges()).extracting(ProcessorCharge::key).containsExactly(key);
    }
}
