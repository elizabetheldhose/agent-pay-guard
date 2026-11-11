package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;

/**
 * The one place that turns a stored payment state into words. Used for the task summary; the page
 * uses the same wording from the same stored state. "Nothing was charged" appears only where the
 * state proves it: a gate refusal never reserved anything, a processor decline is a definite answer,
 * a cancelled payment never reached the processor. UNKNOWN and MANUAL_REVIEW never say it.
 */
final class PaymentText {
    private PaymentText() {
    }

    static final String UNKNOWN = "Confirming payment… you won't be charged twice.";
    static final String MANUAL_REVIEW = "Payment under review. We'll update you.";

    /** @param executionState null while the gate has not approved the attempt */
    static String sentence(String gateState, String executionState, String failedCheck, String reason,
                           long amountPaise) {
        String gate = gateState == null ? "" : gateState;
        switch (gate) {
            case "EXPIRED":
                return "You didn't answer in time. Nothing was charged.";
            case "REJECTED":
                if ("USER_DECLINED".equals(failedCheck)) {
                    return "You declined this payment. Nothing was charged.";
                }
                return "Payment not allowed: " + stripStop(reason == null || reason.isBlank()
                        ? "stopped by the " + (failedCheck == null ? "authorization" : failedCheck) + " check" : reason)
                        + ". Nothing was charged.";
            case "NEEDS_USER":
                return "Waiting for your OK.";
            default:
                break;
        }
        String execution = executionState == null ? "" : executionState;
        return switch (execution) {
            case "SUCCEEDED" -> "Payment complete. Paid " + Rupees.format(amountPaise) + ".";
            case "UNKNOWN" -> UNKNOWN;
            case "MANUAL_REVIEW" -> MANUAL_REVIEW;
            case "FAILED" -> "Payment declined. Nothing was charged.";
            case "CANCELLED" -> "Payment cancelled. Nothing was charged.";
            default -> "Paying…";
        };
    }

    /** True once the payment can no longer change on its own (UNKNOWN and MANUAL_REVIEW can still turn into SUCCEEDED). */
    static boolean settled(String gateState, String executionState) {
        if ("REJECTED".equals(gateState) || "EXPIRED".equals(gateState)) {
            return true;
        }
        return "SUCCEEDED".equals(executionState) || "FAILED".equals(executionState)
                || "CANCELLED".equals(executionState);
    }

    static String stripStop(String text) {
        return text.replaceAll("[.\s]+$", "");
    }
}
