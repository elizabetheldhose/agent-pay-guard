package io.github.elizabetheldhose.forensic.trust.attempt;

/**
 * The gate's checks in the order they run, with the {@code failedCheck} code each one reports.
 * SELLER_UNVERIFIED, SELLER and ASK_ABOVE never reject: they send the attempt to the user (NEEDS_USER).
 *
 * <p>Checks are persisted and compared by {@link #name()} and {@link #failureCode()}, never by
 * ordinal, so the position of a constant only changes the order of the ledger's {@code checks}
 * array.</p>
 */
public enum Check {
    SIGNATURE("SIGNATURE"),
    IDEMPOTENCY("IDEMPOTENCY_CONFLICT"),
    TIMESTAMP("STALE_TIMESTAMP"),
    NONCE("NONCE_REUSED"),
    /** The user already has a payment whose money is not settled (PENDING, EXECUTING, UNKNOWN or MANUAL_REVIEW). */
    PAYMENT_IN_PROGRESS("PAYMENT_IN_PROGRESS"),
    MANDATE("MANDATE"),
    SNAPSHOT("SNAPSHOT"),
    CATEGORY("CATEGORY"),
    PRICE("PRICE_MISMATCH"),
    AVAILABILITY("PRODUCT_UNAVAILABLE"),
    PER_ORDER_LIMIT("PER_ORDER_LIMIT"),
    WEEKLY_LIMIT("WEEKLY_LIMIT"),
    /** A seller in the cart is not verified on the platform (seller.verified = false, read at decision time). */
    SELLER_UNVERIFIED("SELLER_UNVERIFIED"),
    /** A seller in the cart is not in this mandate's allowlist (NEW_SELLER). */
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
