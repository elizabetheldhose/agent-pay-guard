package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentClaimService.Job;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Step 3 of the executor: save what the processor said, in one short transaction, never while the
 * processor is being called. The result is applied only if the caller still holds the lease
 * ({@code lease_token}) and the payment is still EXECUTING or UNKNOWN; otherwise another executor
 * owns the row now and this stale result is dropped.
 *
 * <p>A decline releases the reserved amount to {@code reserved_period_start}, the week it was
 * reserved in, in the same transaction. Lock order: attempt+outbox → mandate_period → ledger head.</p>
 */
@Service
public class PaymentResultService {
    private final PaymentRepository payments;
    private final MandateRepository mandates;
    private final PaymentLedger ledger;
    private final PaymentCartClearer cartClearer;
    private final PaymentProperties properties;
    private final Clock clock;

    public PaymentResultService(PaymentRepository payments, MandateRepository mandates, PaymentLedger ledger,
                                PaymentCartClearer cartClearer, PaymentProperties properties, Clock clock) {
        this.payments = payments;
        this.mandates = mandates;
        this.ledger = ledger;
        this.cartClearer = cartClearer;
        this.properties = properties;
        this.clock = clock;
    }

    /** @return false if the result was stale and dropped */
    @Transactional
    public boolean apply(Job job, PaymentResolution resolution) {
        Instant now = UtcMicros.truncate(clock.instant());
        Optional<PaymentRow> locked = payments.lock(job.attemptId());
        if (locked.isEmpty()) {
            return false;
        }
        PaymentRow row = locked.get();
        boolean mine = "PENDING".equals(row.outboxStatus()) && job.leaseToken().equals(row.leaseToken())
                && ("EXECUTING".equals(row.executionState()) || "UNKNOWN".equals(row.executionState()));
        if (!mine) {
            return false;
        }
        String from = row.executionState();
        boolean wasUnknown = "UNKNOWN".equals(from);
        String via = resolution.via().name();

        switch (resolution.kind()) {
            case SUCCEEDED -> {
                Map<String, Object> cleared = settleSucceeded(row, now);
                if (wasUnknown) {
                    ledger.append("PAYMENT_RECONCILED", row, from, "SUCCEEDED",
                            Map.of("result", "SUCCEEDED", "via", via, "releasedPaise", 0L));
                } else {
                    ledger.append("PAYMENT_SUCCEEDED", row, from, "SUCCEEDED", Map.of("via", via));
                }
                ledger.cartCleared(row, cleared);
            }
            case DECLINED -> {
                payments.finish(row.attemptId(), "FAILED", now, "declined by the processor");
                long released = release(row);
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("via", via);
                extra.put("releasedPaise", released);
                if (wasUnknown) {
                    extra.put("result", "FAILED");
                    ledger.append("PAYMENT_RECONCILED", row, from, "FAILED", extra);
                } else {
                    ledger.append("PAYMENT_FAILED", row, from, "FAILED", extra);
                }
            }
            case DEFERRED -> {
                payments.defer(row.attemptId(), now.plusSeconds(1));
            }
            case UNRESOLVED -> unresolved(row, resolution, from, now);
        }
        return true;
    }

    /**
     * A person settles a MANUAL_REVIEW payment. Goes through the same state change, budget release and ledger
     * entries as a processor answer, so there is no second way to write payment state.
     * SUCCEEDED keeps the reservation (the money moved); FAILED releases it to the week it was reserved in.
     * Only the payment's own user, only from MANUAL_REVIEW; anything else changes nothing.
     *
     * @param result {@code SUCCEEDED} or {@code FAILED}
     */
    @Transactional
    public void resolveManualReview(long userId, UUID attemptId, String result, String note) {
        Instant now = UtcMicros.truncate(clock.instant());
        PaymentRow row = payments.lock(attemptId).filter(r -> r.userId() == userId)
                .orElseThrow(() -> TrustProblem.notFound("Payment"));
        if (!"MANUAL_REVIEW".equals(row.executionState())) {
            throw TrustProblem.conflict("not_in_manual_review",
                    "This payment is not waiting for a manual decision (it is "
                            + row.executionState().toLowerCase() + ").");
        }
        boolean succeeded = "SUCCEEDED".equals(result);
        if (!succeeded && !"FAILED".equals(result)) {
            throw TrustProblem.badRequest("result must be SUCCEEDED or FAILED.");
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        resolved.put("result", result);
        resolved.put("resolvedBy", "USER");
        resolved.put("note", note == null ? "" : note);
        resolved.put("releasedPaise", succeeded || !row.reservesBudget() ? 0L : row.amountPaise());
        // Lock order: attempt+outbox (locked above) -> mandate_period -> ledger head, so the release comes first.
        Map<String, Object> cleared = null;
        if (succeeded) {
            cleared = settleSucceeded(row, now);
        } else {
            payments.finish(row.attemptId(), "FAILED", now, "resolved manually: not paid");
            release(row);
        }
        ledger.append("PAYMENT_MANUAL_RESOLVED", row, "MANUAL_REVIEW", result, resolved);
        if (succeeded) {
            ledger.append("PAYMENT_SUCCEEDED", row, "MANUAL_REVIEW", "SUCCEEDED", Map.of("via", "MANUAL"));
            ledger.cartCleared(row, cleared);
        } else {
            ledger.append("PAYMENT_FAILED", row, "MANUAL_REVIEW", "FAILED",
                    Map.of("via", "MANUAL", "releasedPaise", row.reservesBudget() ? row.amountPaise() : 0L));
        }
    }

    /**
     * Gives an agent payment's reserved amount back to the week it was reserved in. A person's own payment never
     * reserved anything, so there is nothing to give back.
     *
     * @return the amount released (0 for a USER payment)
     */
    private long release(PaymentRow row) {
        if (!row.reservesBudget()) {
            return 0L;
        }
        mandates.release(row.mandateId(), row.reservedPeriodStart(), row.amountPaise());
        return row.amountPaise();
    }

    /**
     * The one way a payment becomes SUCCEEDED (a processor answer, a status query or a person's decision): the state
     * changes and the paid lines leave the cart in the same transaction. FAILED, DECLINED and CANCELLED never touch
     * the cart, so the user can try again.
     *
     * @return the PAYMENT_CART_CLEARED ledger payload; the caller appends it after its own entries
     */
    private Map<String, Object> settleSucceeded(PaymentRow row, Instant now) {
        payments.finish(row.attemptId(), "SUCCEEDED", now, null);
        return cartClearer.clear(row, now);
    }

    private void unresolved(PaymentRow row, PaymentResolution resolution, String from, Instant now) {
        int tries = row.tries() + 1;
        String error = resolution.detail();
        if ("EXECUTING".equals(from)) {
            ledger.append("PAYMENT_UNKNOWN", row, from, "UNKNOWN", Map.of("cause", String.valueOf(error), "tries", tries));
        }
        if (tries >= properties.executor().maxTries()) {
            // Still no answer after the last try. The reservation stays: a person decides, and the
            // budget is never released on a guess.
            payments.finish(row.attemptId(), "MANUAL_REVIEW", null, error, tries);
            ledger.append("PAYMENT_MANUAL_REVIEW", row, "UNKNOWN", "MANUAL_REVIEW",
                    Map.of("tries", tries, "lastError", String.valueOf(error)));
            return;
        }
        payments.retryLater(row.attemptId(), "UNKNOWN", tries, now.plus(backoff(tries)), error);
    }

    /** base * 2^(tries-1), at most the cap. */
    Duration backoff(int tries) {
        PaymentProperties.Executor executor = properties.executor();
        Duration delay = executor.backoffBase();
        for (int i = 1; i < tries && delay.compareTo(executor.backoffCap()) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(executor.backoffCap()) > 0 ? executor.backoffCap() : delay;
    }
}
