package io.github.elizabetheldhose.forensic.trust.payment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 50 approved payments (one per user: a user can have only one unresolved payment), random faults (one-shot and sticky) and simulated executor crashes for a
 * few rounds, then the faults stop and recovery runs until it converges. What must hold at the end,
 * whatever order things went wrong in:
 * <ul>
 *   <li>every attempt is terminal;</li>
 *   <li>the processor holds at most one charge per key;</li>
 *   <li>an attempt is SUCCEEDED if and only if the processor holds a charge for its key;</li>
 *   <li>the weekly budget equals exactly the money that moved, and the ledger chain verifies.</li>
 * </ul>
 */
class PaymentChaosTest extends PaymentTestSupport {
    private static final String[] MODES = {"DECLINE", "TIMEOUT_NO_CHARGE", "CHARGE_THEN_TIMEOUT",
            "ERROR_500_AFTER_CHARGE", "ERROR_500_NO_CHARGE", "SLOW", "ERROR_500_NO_CHARGE", "NONE"};

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
    }

    @Test
    void fiftyPaymentsWithRandomFaultsConvergeToConsistentFinalStates() throws Exception {
        List<Payer> payers = payers(50);
        List<UUID> attempts = approvedAttemptsOfDifferentUsers(payers);
        freezeClock();
        Random random = new Random(20260611L);

        for (int round = 0; round < 3; round++) {
            String mode = MODES[random.nextInt(MODES.length)];
            fault(mode, random.nextBoolean());
            crashHook.crashAfterSuccess(random.nextInt(4));
            executor.pollOnce();
            advance(Duration.ofSeconds(61)); // past every backoff, every lease and the breaker's pause
        }
        clearFault();
        crashHook.reset();

        int rounds = settle(40);
        assertThat(rounds).as("recovery converged").isPositive();

        int succeeded = 0;
        for (UUID attempt : attempts) {
            String state = executionState(attempt);
            assertThat(state).as("attempt %s is terminal", attempt).isIn("SUCCEEDED", "FAILED");
            assertThat(outboxStatus(attempt)).isEqualTo("DONE");
            assertThat(gateState(attempt)).isEqualTo("APPROVED");

            assertThat(chargesFor(attempt).size()).as("at most one charge per key").isLessThanOrEqualTo(1);
            boolean processorHoldsACharge = succeededChargesFor(attempt) == 1;
            assertThat("SUCCEEDED".equals(state)).as("SUCCEEDED iff the processor holds a charge (%s)", attempt)
                    .isEqualTo(processorHoldsACharge);
            if (processorHoldsACharge) {
                succeeded++;
            }
        }
        assertThat(processorCharges().stream().filter(c -> "SUCCEEDED".equals(c.status())).count())
                .as("no charge exists that no attempt owns").isEqualTo(succeeded);
        assertThat(spentAcross(payers)).as("budget equals the money that moved")
                .isEqualTo((long) succeeded * ONE_ITEM_TOTAL);
        assertLedgerChainsValid(payers);
    }
}
