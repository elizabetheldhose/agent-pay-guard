package io.github.elizabetheldhose.forensic.assistant.llm;

/**
 * The model reported a prompt as large as its whole context window, so the start of the conversation may have
 * been dropped silently. The call was answered and is recorded (it carries the usage), but the reply must not
 * be used: the task ends FAILED with {@link #REASON}.
 */
public class LlmContextTruncatedException extends LlmCallException {
    public static final String REASON =
            "The local model may have run out of memory for this request, so I can't trust its answer";

    public LlmContextTruncatedException(LlmClient.Usage usage, long contextTokens) {
        super("The prompt (" + usage.inputTokens() + " tokens) fills the model's context window ("
                + contextTokens + " tokens); the reply is discarded", usage);
    }
}
