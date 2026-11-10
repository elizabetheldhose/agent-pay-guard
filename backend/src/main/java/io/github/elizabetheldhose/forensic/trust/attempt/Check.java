package io.github.elizabetheldhose.forensic.trust.attempt;

/**
 * The gate's checks in the order they run, with the {@code failedCheck} code each one reports.
 * SELLER and ASK_ABOVE never reject: they send the attempt to the user (NEEDS_USER).
 */
public enum Check {
    SIGNATURE("SIGNATURE"),
    IDEMPOTENCY("IDEMPOTENCY_CONFLICT"),
    TIMESTAMP("STALE_TIMESTAMP"),
    NONCE("NONCE_REUSED"),
    MANDATE("MANDATE"),
    SNAPSHOT("SNAPSHOT"),
    CATEGORY("CATEGORY"),
    PRICE("PRICE_MISMATCH"),
    AVAILABILITY("PRODUCT_UNAVAILABLE"),
    PER_ORDER_LIMIT("PER_ORDER_LIMIT"),
    WEEKLY_LIMIT("WEEKLY_LIMIT"),
    SELLER("NEW_SELLER"),
    ASK_ABOVE("ASK_ABOVE");

    private final String failureCode;

    Check(String failureCode) {
        this.failureCode = failureCode;
    }

    public String failureCode() {
        return failureCode;
    }
}
