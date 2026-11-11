package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Appends the payment events to the user's hash-chained ledger: PAYMENT_EXECUTING,
 * PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_UNKNOWN, PAYMENT_RECONCILED (a payment that was
 * UNKNOWN reached its final answer), PAYMENT_MANUAL_REVIEW and PAYMENT_CANCELLED. Must run inside
 * the transaction that changes the state, and after every other lock (the ledger head is last).
 */
@Component
class PaymentLedger {
    private final LedgerService ledger;

    PaymentLedger(LedgerService ledger) {
        this.ledger = ledger;
    }

    void append(String type, PaymentRow row, String from, String to, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", row.attemptId().toString());
        payload.put("mandateId", row.mandateId().toString());
        payload.put("amountPaise", row.amountPaise());
        payload.put("processorKey", row.processorKey().toString());
        payload.put("from", from);
        payload.put("to", to);
        payload.put("reservedPeriodStart", row.reservedPeriodStart().toString());
        payload.putAll(extra);
        ledger.append(row.userId(), type, payload);
    }
}
