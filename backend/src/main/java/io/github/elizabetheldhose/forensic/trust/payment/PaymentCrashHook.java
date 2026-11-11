package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * A seam for TESTS to simulate the executor dying at the worst moment: after the processor
 * answered and before the answer is saved. The bean in the application does nothing; a test
 * registers its own {@code @Primary} implementation that throws {@link SimulatedCrash}.
 */
public interface PaymentCrashHook {
    void afterProcessorCall(UUID attemptId, PaymentResolution resolution);

    /** Thrown by a test hook. The executor leaves the row exactly as a dead process would. */
    class SimulatedCrash extends RuntimeException {
        public SimulatedCrash(String message) {
            super(message);
        }
    }

    @Component
    class None implements PaymentCrashHook {
        @Override
        public void afterProcessorCall(UUID attemptId, PaymentResolution resolution) {
        }
    }
}
