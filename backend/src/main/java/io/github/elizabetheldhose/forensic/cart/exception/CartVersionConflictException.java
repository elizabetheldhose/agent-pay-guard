package io.github.elizabetheldhose.forensic.cart.exception;

public class CartVersionConflictException extends RuntimeException {
    private final long currentVersion;

    public CartVersionConflictException(long expectedVersion, long currentVersion) {
        super("Cart version " + expectedVersion + " is stale; current version is " + currentVersion + ".");
        this.currentVersion = currentVersion;
    }

    public long getCurrentVersion() {
        return currentVersion;
    }
}
