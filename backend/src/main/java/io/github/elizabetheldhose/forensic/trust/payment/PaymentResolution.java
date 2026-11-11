package io.github.elizabetheldhose.forensic.trust.payment;

/**
 * What one executor round learned about a payment.
 *
 * @param kind   SUCCEEDED and DECLINED are final answers from the processor; UNRESOLVED means no
 *               answer (timeout, 5xx, connection error); DEFERRED means a re-send was held back by
 *               the circuit breaker
 * @param via    which call produced the answer
 * @param detail why it is unresolved, for last_error and the ledger
 */
public record PaymentResolution(Kind kind, Via via, String detail) {
    public enum Kind { SUCCEEDED, DECLINED, UNRESOLVED, DEFERRED }

    /** CHARGE: the first charge. QUERY: a status query. RESEND: a re-send after the query said NOT_FOUND. */
    public enum Via { CHARGE, QUERY, RESEND }
}
