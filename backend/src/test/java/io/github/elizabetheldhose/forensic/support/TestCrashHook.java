package io.github.elizabetheldhose.forensic.support;

import io.github.elizabetheldhose.forensic.trust.payment.PaymentCrashHook;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentResolution;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Simulates the executor dying at the worst moment: AFTER the processor reported a success and
 * BEFORE the result is saved. Arm it with {@link #crashAfterSuccess}; it is disarmed before every test.
 */
public class TestCrashHook implements PaymentCrashHook {
    private final AtomicInteger remaining = new AtomicInteger();
    private final AtomicInteger crashes = new AtomicInteger();

    /** The next {@code times} successful charges are never saved. */
    public void crashAfterSuccess(int times) {
        remaining.set(times);
    }

    public int crashes() {
        return crashes.get();
    }

    public void reset() {
        remaining.set(0);
        crashes.set(0);
    }

    @Override
    public void afterProcessorCall(UUID attemptId, PaymentResolution resolution) {
        if (resolution.kind() == PaymentResolution.Kind.SUCCEEDED
                && remaining.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
            crashes.incrementAndGet();
            throw new SimulatedCrash("simulated executor crash after a successful charge of " + attemptId);
        }
    }
}
