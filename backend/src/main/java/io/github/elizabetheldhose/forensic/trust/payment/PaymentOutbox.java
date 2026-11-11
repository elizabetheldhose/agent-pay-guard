package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Queues an APPROVED attempt for payment. Both ways an attempt becomes APPROVED (the gate, and the
 * user approving a NEEDS_USER attempt) call this in the same transaction that reserves the budget,
 * so "approved and reserved" and "queued for payment" can never be separated by a crash.
 */
@Component
public class PaymentOutbox {
    private final PaymentRepository payments;

    public PaymentOutbox(PaymentRepository payments) {
        this.payments = payments;
    }

    /**
     * @param reservedWeek the IST week whose budget was just reserved; kept on the attempt so a
     *                     release always returns the amount to that same week
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(UUID attemptId, LocalDate reservedWeek, Instant now) {
        payments.enqueue(attemptId, reservedWeek, now);
    }
}
