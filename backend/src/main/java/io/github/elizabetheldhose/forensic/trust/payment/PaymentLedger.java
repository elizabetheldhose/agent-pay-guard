package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Appends the payment events to the user's hash-chained ledger: PAYMENT_EXECUTING,
 * PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_UNKNOWN, PAYMENT_RECONCILED (a payment that was
 * UNKNOWN reached its final answer), PAYMENT_MANUAL_REVIEW, PAYMENT_MANUAL_RESOLVED, PAYMENT_CANCELLED and
 * PAYMENT_CART_CLEARED (which cart lines a SUCCEEDED payment took out of the cart). Every entry records the payer
 * (AGENT or USER). Must run inside
 * the transaction that changes the state, and after every other lock (the ledger head is last).
 */
@Component
class PaymentLedger {
    private final LedgerService ledger;

    PaymentLedger(LedgerService ledger) {
        this.ledger = ledger;
    }

    /** Which lines a SUCCEEDED payment removed from the cart (always written, even when nothing was removed). */
    void cartCleared(PaymentRow row, Map<String, Object> payload) {
        ledger.append(row.userId(), "PAYMENT_CART_CLEARED", payload);
    }

    void append(String type, PaymentRow row, String from, String to, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", row.attemptId().toString());
        payload.put("payer", row.payer());
        if (row.reservesBudget()) {
            // A person's own payment has no mandate and reserves no weekly budget.
            payload.put("mandateId", row.mandateId().toString());
        }
        payload.put("amountPaise", row.amountPaise());
        payload.put("processorKey", row.processorKey().toString());
        payload.put("from", from);
        payload.put("to", to);
        if (row.reservesBudget()) {
            payload.put("reservedPeriodStart", row.reservedPeriodStart().toString());
        }
        payload.putAll(extra);
        ledger.append(row.userId(), type, payload);
    }
}
