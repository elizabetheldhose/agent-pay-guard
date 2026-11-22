package io.github.elizabetheldhose.forensic.assistant.llm;

/** A model call did not answer within the per-call timeout. Never retried. */
public class LlmTimeoutException extends RuntimeException {
    private final long timeoutSeconds;

    public LlmTimeoutException(long timeoutSeconds) {
        super("The model did not answer within " + timeoutSeconds + " seconds");
        this.timeoutSeconds = timeoutSeconds;
    }

    public long timeoutSeconds() {
        return timeoutSeconds;
    }
}
