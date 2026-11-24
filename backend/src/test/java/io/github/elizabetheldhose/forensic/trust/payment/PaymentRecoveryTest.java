package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Action;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The executor dies, the lease runs out, the week changes: money is still neither lost nor doubled. */
class PaymentRecoveryTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(1_000_000);
    }

    @Test
    void crashAfterASuccessfulChargeIsRecoveredToSucceededWithExactlyOneCharge() throws Exception {
        UUID attempt = approvedAttempt();
        freezeClock();
        crashHook.crashAfterSuccess(1);

        executor.pollOnce();

        assertThat(crashHook.crashes()).as("the executor 'died' after the charge").isEqualTo(1);
        assertThat(succeededChargesFor(attempt)).as("the money moved").isEqualTo(1);
        assertThat(executionState(attempt)).as("but the result was never saved").isEqualTo("EXECUTING");
        assertThat(outboxStatus(attempt)).isEqualTo("PENDING");
        assertThat(executor.pollOnce()).as("a live lease keeps everyone else away").isZero();
        assertThat(executionState(attempt)).isEqualTo("EXECUTING");

        advance(Duration.ofSeconds(31)); // the lease (30 s) has expired
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).as("exactly one charge, found by its key").hasSize(1);
        assertThat(chargesFor(attempt).getFirst().requestCount()).as("never re-sent").isEqualTo(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        assertThat(outboxStatus(attempt)).isEqualTo("DONE");
        assertThat(paymentLedger(user)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_UNKNOWN", "PAYMENT_RECONCILED",
                "PAYMENT_CART_CLEARED");
        assertLedgerChainValid(user);
    }

    @Test
    void crashBeforeTheChargeIsRecoveredByASendWithTheSameKey() throws Exception {
        UUID attempt = approvedAttempt();
        freezeClock();

        // The executor claimed the payment and died before it called the processor at all.
        Job job = claims.claimNext(false).orElseThrow();
        assertThat(job.action()).isEqualTo(Action.CHARGE);
        assertThat(executionState(attempt)).isEqualTo("EXECUTING");
        assertThat(chargesFor(attempt)).isEmpty();

        advance(Duration.ofSeconds(31));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(chargesFor(attempt)).hasSize(1);
        assertThat(tries(attempt)).as("the dead executor's round counted as one unresolved try").isEqualTo(1);
    }

    @Test
    void aStaleExecutorCannotOverwriteTheOneThatTookOver() throws Exception {
        UUID attempt = approvedAttempt();
        freezeClock();
        Job slow = claims.claimNext(false).orElseThrow();

        advance(Duration.ofSeconds(31)); // the first executor stalled; its lease expired
        Job takeover = claims.claimNext(false).orElseThrow();
        assertThat(takeover.attemptId()).isEqualTo(slow.attemptId());
        assertThat(takeover.leaseToken()).isNotEqualTo(slow.leaseToken());
        assertThat(takeover.action()).isEqualTo(Action.QUERY);

        // The stalled executor wakes up and tries to save a "declined" it saw long ago.
        boolean applied = results.apply(slow, new PaymentResolution(PaymentResolution.Kind.DECLINED,
                PaymentResolution.Via.CHARGE, null));

        assertThat(applied).as("a stale result is dropped").isFalse();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        assertThat(spent(mandateId)).as("nothing was released").isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void aDeclineReleasesTheBudgetIntoTheWeekItWasReservedInEvenIfTheWeekChanged() throws Exception {
        // Wednesday 06:00 UTC of a coming week; a mandate is valid for 7 days, so +5 days is Monday of the NEXT IST week.
        Instant wednesday = Instant.now().atZone(ZoneOffset.UTC).toLocalDate()
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.WEDNESDAY)).atTime(6, 0).toInstant(ZoneOffset.UTC);
        clock.set(wednesday);
        TestAgent other = registerAgent(user, "Weekly helper");
        String mandate = simpleMandate(user, other, 1_000_000);
        LocalDate firstWeek = IstWeek.periodStart(wednesday);

        UUID first = decideAndGetId(other, mandate);
        assertThat(jdbc.queryForObject("SELECT reserved_period_start FROM payment_attempt WHERE id = ?",
                LocalDate.class, first)).as("the week is remembered on the attempt").isEqualTo(firstWeek);
        assertThat(spentIn(mandate, firstWeek)).isEqualTo(ONE_ITEM_TOTAL);

        fault("ERROR_500_NO_CHARGE", false);
        executor.pollOnce();
        assertThat(executionState(first)).isEqualTo("UNKNOWN");

        // The calendar moves to the next IST week. While the first payment is unresolved the user cannot be approved
        // for another one, so budget that is already reserved in the new week is put there directly (a fixture row):
        // a decline that wrongly released into the CURRENT week would take it below what it holds.
        Instant nextWeekMonday = advance(Duration.ofDays(5));
        LocalDate secondWeek = IstWeek.periodStart(nextWeekMonday);
        assertThat(secondWeek).isAfter(firstWeek);
        jdbc.update("INSERT INTO mandate_period (mandate_id, period_start, spent_paise) VALUES (?::uuid, ?, ?)",
                mandate, secondWeek, ONE_ITEM_TOTAL);

        fault("DECLINE", false);
        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(first)).isEqualTo("FAILED");
        assertThat(spentIn(mandate, firstWeek)).as("returned to the week it was reserved in").isZero();
        assertThat(spentIn(mandate, secondWeek)).as("the current week is untouched").isEqualTo(ONE_ITEM_TOTAL);
        assertLedgerChainValid(user);
    }

    private UUID decideAndGetId(TestAgent forAgent, String forMandate) throws Exception {
        var decision = decide(forAgent, attemptFor(forMandate, snapshot(forAgent)));
        assertDecision(decision, "APPROVED", null);
        return UUID.fromString(decision.get("attemptId").asText());
    }
}
