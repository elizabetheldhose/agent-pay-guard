package io.github.elizabetheldhose.forensic.trust.payment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Backoff, MANUAL_REVIEW after the last try, and the circuit breaker. */
class PaymentRetryLimitsTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
    }

    @Test
    void afterEightUnresolvedTriesThePaymentGoesToManualReviewAndKeepsItsReservation() throws Exception {
        UUID attempt = approvedAttempt();
        freezeClock();
        fault("ERROR_500_NO_CHARGE", true);

        long[] expectedBackoffSeconds = {1, 2, 4, 8, 16, 32, 60}; // base 1 s, doubling, capped at 60 s
        for (int round = 1; round <= 7; round++) {
            executor.pollOnce();
            assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
            assertThat(tries(attempt)).isEqualTo(round);
            Instant nextRun = jdbc.queryForObject("SELECT next_run_at FROM payment_outbox WHERE attempt_id = ?",
                    java.time.OffsetDateTime.class, attempt).toInstant();
            assertThat(Duration.between(clock.instant(), nextRun))
                    .as("backoff after unresolved try %d", round)
                    .isEqualTo(Duration.ofSeconds(expectedBackoffSeconds[round - 1]));
            assertThat(executor.pollOnce()).as("not due before its backoff").isZero();
            advance(Duration.ofSeconds(expectedBackoffSeconds[round - 1]));
        }

        executor.pollOnce(); // the 8th unresolved round

        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
        assertThat(tries(attempt)).isEqualTo(8);
        assertThat(outboxStatus(attempt)).as("nobody retries it any more").isEqualTo("DONE");
        assertThat(spent(mandateId)).as("the reservation is kept: the safe direction").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(chargesFor(attempt)).isEmpty();
        assertThat(paymentLedger(user).getLast()).isEqualTo("PAYMENT_MANUAL_REVIEW");
        assertThat(paymentLedger(user)).containsOnlyOnce("PAYMENT_UNKNOWN").containsOnlyOnce("PAYMENT_MANUAL_REVIEW");

        clearFault();
        advance(Duration.ofHours(1));
        assertThat(executor.pollOnce()).isZero();
        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
        assertLedgerChainValid(user);
    }

    @Test
    void theCircuitBreakerPausesNewChargesButNotStatusQueriesAndThenCloses() throws Exception {
        // Six payments (six users: one unresolved payment each) whose charges succeed at the processor but whose
        // answers are 500s.
        List<Payer> sixPayers = payers(6);
        List<UUID> unknown = approvedAttemptsOfDifferentUsers(sixPayers);
        freezeClock();
        fault("ERROR_500_AFTER_CHARGE", true);

        executor.pollOnce();

        for (UUID attempt : unknown) {
            assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        }
        assertThat(circuitBreaker.chargesAllowed()).as("5 consecutive 5xx opened the breaker").isFalse();

        // A new payment (another user's) arrives while the breaker is open.
        Payer freshPayer = newPayer();
        UUID fresh = approvedAttempt(freshPayer);
        advance(Duration.ofSeconds(2)); // the status queries are due; the breaker pause (30 s) is not over
        executor.pollOnce();

        assertThat(circuitBreaker.chargesAllowed()).isFalse();
        assertThat(executionState(fresh)).as("no new charge while the breaker is open").isEqualTo("PENDING");
        assertThat(chargesFor(fresh)).isEmpty();
        for (UUID attempt : unknown) {
            assertThat(executionState(attempt)).as("status queries continue and resolve").isEqualTo("SUCCEEDED");
            assertThat(chargesFor(attempt).getFirst().requestCount()).as("found by query, not re-sent").isEqualTo(1);
        }

        clearFault();
        advance(Duration.ofSeconds(31));
        assertThat(circuitBreaker.chargesAllowed()).as("the breaker closed after its pause").isTrue();
        executor.pollOnce();

        assertThat(executionState(fresh)).isEqualTo("SUCCEEDED");
        assertThat(processorCharges()).hasSize(7);
        assertThat(spentAcross(sixPayers) + spent(freshPayer.mandateId())).isEqualTo(7 * ONE_ITEM_TOTAL);
        assertLedgerChainsValid(sixPayers);
        assertLedgerChainValid(freshPayer.user());
    }

    @Test
    void aBlockedResendIsDeferredWithoutCountingATry() throws Exception {
        List<UUID> attempts = approvedAttemptsOfDifferentUsers(payers(6)); // six users: one unresolved payment each
        freezeClock();
        fault("ERROR_500_NO_CHARGE", true);
        executor.pollOnce(); // all six: 500 without a charge, breaker opens
        assertThat(circuitBreaker.chargesAllowed()).isFalse();

        advance(Duration.ofSeconds(2));
        executor.pollOnce(); // queries say NOT_FOUND, but the re-send is held back

        for (UUID attempt : attempts) {
            assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
            assertThat(tries(attempt)).as("a deferral is not an unresolved try").isEqualTo(1);
        }
        assertThat(processorCharges()).isEmpty();

        clearFault();
        advance(Duration.ofSeconds(31));
        executor.pollOnce();
        for (UUID attempt : attempts) {
            assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        }
        assertThat(processorCharges()).hasSize(6);
    }
}
