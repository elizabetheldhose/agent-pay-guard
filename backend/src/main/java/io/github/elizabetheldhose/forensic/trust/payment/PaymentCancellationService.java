package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Revoking a mandate or an agent cancels the payments that were approved but have NOT started yet
 * (PENDING), in the same transaction as the revoke: execution_state CANCELLED (terminal), the
 * reserved amount returned to the week it was reserved in, the outbox row DONE, and a
 * PAYMENT_CANCELLED ledger entry. EXECUTING and UNKNOWN payments are never cancelled: a charge may
 * already exist at the processor, so they run to their real outcome.
 *
 * <p>Two steps, so the lock order holds: {@link #cancelPendingFor} takes every lock (attempt+outbox,
 * mandate_period), then the caller appends its own ledger entries, then {@link #record} appends
 * PAYMENT_CANCELLED (the ledger head is always last).</p>
 */
@Service
public class PaymentCancellationService {
    private final PaymentRepository payments;
    private final MandateRepository mandates;
    private final PaymentLedger ledger;

    public PaymentCancellationService(PaymentRepository payments, MandateRepository mandates, PaymentLedger ledger) {
        this.payments = payments;
        this.mandates = mandates;
        this.ledger = ledger;
    }

    /** A payment that was cancelled; pass the list to {@link #record}. */
    public record Cancelled(PaymentRow payment, String reason) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Cancelled> cancelPendingForMandate(UUID mandateId, String reason) {
        return cancel(payments.lockPendingForMandate(mandateId), reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Cancelled> cancelPendingForAgent(UUID agentId, String reason) {
        return cancel(payments.lockPendingForAgent(agentId), reason);
    }

    private List<Cancelled> cancel(List<PaymentRow> pending, String reason) {
        for (PaymentRow row : pending) {
            payments.finish(row.attemptId(), "CANCELLED", null, "cancelled: " + reason);
            mandates.release(row.mandateId(), row.reservedPeriodStart(), row.amountPaise());
        }
        return pending.stream().map(row -> new Cancelled(row, reason)).toList();
    }

    /** Appends PAYMENT_CANCELLED for each cancelled payment. Call after every lock has been taken. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(List<Cancelled> cancelled) {
        for (Cancelled c : cancelled) {
            ledger.append("PAYMENT_CANCELLED", c.payment(), "PENDING", "CANCELLED",
                    Map.of("reason", c.reason(), "releasedPaise", c.payment().amountPaise()));
        }
    }
}
