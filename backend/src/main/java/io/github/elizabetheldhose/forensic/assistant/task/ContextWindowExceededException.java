package io.github.elizabetheldhose.forensic.assistant.task;

/**
 * Thrown by {@link MeteredLlm} before a call: the request (estimated prompt plus the reply budget) would not
 * fit in the model's context window. Nothing was sent, so it is not counted as a model call and no row is
 * written. The task ends FAILED with {@link #REASON}; it is not a safety cap, so it has no limit kind.
 */
public class ContextWindowExceededException extends RuntimeException {
    public static final String REASON =
            "This request needs more text than the local model can hold at once, so I didn't send it";

    public ContextWindowExceededException(long estimatedTokens, long guardTokens) {
        super("Estimated " + estimatedTokens + " tokens (prompt plus reply budget) against a guard of "
                + guardTokens + " tokens");
    }
}
