package io.github.elizabetheldhose.forensic.assistant.llm;

/**
 * A model call that was answered (so tokens were billed) but whose answer cannot be used, for example one
 * cut off at the output limit in the middle of a tool call. Carries the usage so it is still recorded.
 */
public class LlmCallException extends RuntimeException {
    private final LlmClient.Usage usage;

    public LlmCallException(String message, LlmClient.Usage usage) {
        super(message);
        this.usage = usage;
    }

    public LlmClient.Usage usage() {
        return usage;
    }
}
