package io.github.elizabetheldhose.forensic.assistant.llm;

/**
 * The model server could not be reached (not running, wrong address, or the connection dropped). Nothing was
 * answered, so nothing is recorded. The task ends FAILED with {@link #REASON}; the cause is kept for the
 * developer but never shown or logged beyond its class name.
 */
public class LlmUnavailableException extends RuntimeException {
    public static final String REASON =
            "I couldn't reach the local model (Ollama). Is it running, and is the address in the settings right?";

    public LlmUnavailableException(Throwable cause) {
        super("The local model could not be reached", cause);
    }
}
