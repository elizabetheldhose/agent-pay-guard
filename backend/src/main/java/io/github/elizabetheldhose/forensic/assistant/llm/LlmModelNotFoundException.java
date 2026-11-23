package io.github.elizabetheldhose.forensic.assistant.llm;

/** Ollama answered 404: it does not have the configured model (not pulled yet). The task ends FAILED with {@link #reason()}. */
public class LlmModelNotFoundException extends RuntimeException {
    private final String model;

    public LlmModelNotFoundException(String model) {
        super("The local model server does not have model " + model);
        this.model = model;
    }

    /** Written by code; the model id is configuration, not user input. */
    public String reason() {
        return "Ollama doesn't have model " + model + ". Run: ollama pull " + model;
    }
}
