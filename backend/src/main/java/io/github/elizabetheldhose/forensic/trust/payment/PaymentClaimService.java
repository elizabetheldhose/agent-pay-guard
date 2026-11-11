package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Step 1 of the executor: claim ONE due payment in its own short transaction and COMMIT before the
 * processor is called. The row is locked with {@code FOR UPDATE SKIP LOCKED}, so two executors can
 * never claim the same payment, and it is leased, so a crashed executor is recovered when the lease
 * runs out. One payment per transaction keeps the ledger-head lock order trivially deadlock-free.
 */
@Service
public class PaymentClaimService {
    public enum Action { CHARGE, QUERY }

    /** A claimed payment. {@code leaseToken} proves ownership when the result is saved. */
    public record Job(UUID attemptId, UUID processorKey, long amountPaise, UUID leaseToken, Action action) {}

    private final PaymentRepository payments;
    private final PaymentLedger ledger;
    private final PaymentProperties properties;
    private final Clock clock;

    public PaymentClaimService(PaymentRepository payments, PaymentLedger ledger, PaymentProperties properties,
                               Clock clock) {
        this.payments = payments;
        this.ledger = ledger;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param breakerOpen while true, payments that were never charged are left alone
     * @return the claimed payment, or empty when nothing is due
     */
    @Transactional
    public Optional<Job> claimNext(boolean breakerOpen) {
        Instant now = UtcMicros.truncate(clock.instant());
        Optional<PaymentRow> next = payments.lockNextDue(now, breakerOpen);
        if (next.isEmpty()) {
            return Optional.empty();
        }
        PaymentRow row = next.get();
        UUID token = UUID.randomUUID();
        Instant leaseUntil = now.plus(properties.executor().leaseDuration());
        // A row that still carries a lease was held by an executor that never saved its result
        // (it crashed): that round counts as one unresolved try.
        int tries = row.tries() + (row.leaseUntil() != null ? 1 : 0);

        switch (row.executionState()) {
            case "PENDING" -> {
                payments.lease(row.attemptId(), "EXECUTING", tries, leaseUntil, token);
                ledger.append("PAYMENT_EXECUTING", row, "PENDING", "EXECUTING", Map.of("tries", tries));
                return Optional.of(job(row, token, Action.CHARGE));
            }
            case "EXECUTING" -> {
                // The lease expired: the executor died after claiming. The charge may or may not have
                // happened, so this is exactly UNKNOWN: ask the processor, never assume.
                payments.lease(row.attemptId(), "UNKNOWN", tries, leaseUntil, token);
                ledger.append("PAYMENT_UNKNOWN", row, "EXECUTING", "UNKNOWN",
                        Map.of("cause", "LEASE_EXPIRED", "tries", tries));
                return Optional.of(job(row, token, Action.QUERY));
            }
            case "UNKNOWN" -> {
                payments.lease(row.attemptId(), "UNKNOWN", tries, leaseUntil, token);
                return Optional.of(job(row, token, Action.QUERY));
            }
            default -> throw new IllegalStateException("Outbox row " + row.attemptId()
                    + " is PENDING but the attempt is " + row.executionState());
        }
    }

    private static Job job(PaymentRow row, UUID token, Action action) {
        return new Job(row.attemptId(), row.processorKey(), row.amountPaise(), token, action);
    }
}
