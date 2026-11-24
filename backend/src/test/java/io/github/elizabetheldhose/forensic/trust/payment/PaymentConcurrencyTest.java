package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** Several executors polling at once never take the same payment twice (one payment per user: see UnresolvedPaymentGateTest). */
class PaymentConcurrencyTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
    }

    @Test
    void twoPollersClaimingInParallelNeverClaimTheSameRow() throws Exception {
        List<UUID> attempts = approvedAttemptsOfDifferentUsers(payers(30));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<List<Job>>> futures = new ArrayList<>();
        for (int poller = 0; poller < 2; poller++) {
            futures.add(pool.submit(() -> {
                go.await();
                List<Job> mine = new ArrayList<>();
                while (true) {
                    var job = claims.claimNext(false);
                    if (job.isEmpty()) {
                        return mine;
                    }
                    mine.add(job.get());
                }
            }));
        }
        go.countDown();
        List<Job> first = futures.get(0).get();
        List<Job> second = futures.get(1).get();
        pool.shutdown();

        Set<UUID> claimedByFirst = new HashSet<>(first.stream().map(Job::attemptId).toList());
        Set<UUID> claimedBySecond = new HashSet<>(second.stream().map(Job::attemptId).toList());
        assertThat(first.size() + second.size()).as("every payment claimed exactly once").isEqualTo(30);
        assertThat(claimedByFirst).doesNotContainAnyElementsOf(claimedBySecond);
        assertThat(claimedByFirst).hasSize(first.size());
        assertThat(claimedBySecond).hasSize(second.size());
        Set<UUID> all = new HashSet<>(claimedByFirst);
        all.addAll(claimedBySecond);
        assertThat(all).containsExactlyInAnyOrderElementsOf(attempts);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE execution_state = 'EXECUTING'",
                Long.class)).isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'PAYMENT_EXECUTING'",
                Long.class)).as("one PAYMENT_EXECUTING per payment").isEqualTo(30);
    }

    @Test
    void twoExecutorsRunningTogetherChargeEveryPaymentExactlyOnce() throws Exception {
        List<Payer> payers = payers(24);
        List<UUID> attempts = approvedAttemptsOfDifferentUsers(payers);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int poller = 0; poller < 2; poller++) {
            futures.add(pool.submit(() -> {
                go.await();
                int handled = 0;
                int n;
                while ((n = executor.pollOnce()) > 0) {
                    handled += n;
                }
                return handled;
            }));
        }
        go.countDown();
        int handled = futures.get(0).get() + futures.get(1).get();
        pool.shutdown();

        assertThat(handled).isEqualTo(24);
        for (UUID attempt : attempts) {
            assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
            assertThat(chargesFor(attempt)).hasSize(1);
            assertThat(chargesFor(attempt).getFirst().requestCount()).as("sent exactly once").isEqualTo(1);
        }
        assertThat(processorCharges()).hasSize(24);
        assertThat(spentAcross(payers)).isEqualTo(24 * ONE_ITEM_TOTAL);
        assertLedgerChainsValid(payers);
    }
}
