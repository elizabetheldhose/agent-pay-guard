package io.github.elizabetheldhose.forensic.assistant.llm;

/**
 * The provider refused a call because of rate limiting (for example Bedrock's ThrottlingException or an HTTP
 * 429). It is the only failure the gateway retries: nothing was generated, so nothing was billed.
 */
public class LlmThrottledException extends RuntimeException {
    public LlmThrottledException(String message, Throwable cause) {
        super(message, cause);
    }
}
