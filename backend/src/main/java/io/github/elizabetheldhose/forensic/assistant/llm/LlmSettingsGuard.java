package io.github.elizabetheldhose.forensic.assistant.llm;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails startup on a model configuration that would otherwise be silently ignored or silently wrong:
 * the retired single key {@code limely.assistant.llm}, an unknown provider, and (for bedrock) a missing
 * model id or a price left to a default.
 */
@Component
public class LlmSettingsGuard {
    static final String RETIRED_KEY = "limely.assistant.llm";
    static final String INPUT_PRICE_KEY = "limely.assistant.pricing.input-usd-per-million";
    static final String OUTPUT_PRICE_KEY = "limely.assistant.pricing.output-usd-per-million";

    public LlmSettingsGuard(Environment environment, AssistantProperties properties) {
        validate(environment, properties);
    }

    static void validate(Environment environment, AssistantProperties properties) {
        if (environment.containsProperty(RETIRED_KEY)) {
            throw new IllegalStateException("The setting '" + RETIRED_KEY + "' is no longer supported. "
                    + "Use '" + RETIRED_KEY + ".provider' (scripted or bedrock).");
        }
        AssistantProperties.Llm llm = properties.llm();
        if (!"scripted".equals(llm.provider()) && !llm.bedrock() && !llm.usesOllama()) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".provider' must be 'scripted' or 'bedrock' "
                    + "(or 'ollama'), not '" + llm.provider() + "'.");
        }
        // The safety caps for the active provider, the daily budget and its time zone must be usable.
        LlmLimits.resolve(properties.limits(), llm.provider());
        LlmLimits.budgetMicroUsd(properties);
        LlmLimits.zone(properties);
        if (llm.usesOllama()) {
            validateOllama(properties);
        }
        if (!llm.bedrock()) {
            return;
        }
        if (llm.modelId().isBlank()) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".model-id' is required when the provider is bedrock.");
        }
        if (llm.maxOutputTokens() <= 0) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".max-output-tokens' must be positive.");
        }
        for (String key : new String[]{INPUT_PRICE_KEY, OUTPUT_PRICE_KEY}) {
            if (!environment.containsProperty(key)) {
                throw new IllegalStateException("'" + key + "' must be set explicitly when the provider is bedrock, "
                        + "so cost is never computed from a default.");
            }
        }
    }

    private static void validateOllama(AssistantProperties properties) {
        AssistantProperties.Llm llm = properties.llm();
        AssistantProperties.Ollama ollama = llm.ollama();
        String prefix = RETIRED_KEY + ".ollama.";
        if (llm.modelId().isBlank()) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".model-id' is required when the provider is ollama "
                    + "(for example qwen3:4b-instruct-2507-q4_K_M; not the always-thinking qwen3:4b).");
        }
        if (llm.maxOutputTokens() <= 0) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".max-output-tokens' must be positive.");
        }
        try {
            java.net.URI uri = java.net.URI.create(ollama.baseUrl());
            if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("'" + prefix + "base-url' must be an http(s) URL.");
        }
        if (ollama.numCtx() < 2048) {
            throw new IllegalStateException("'" + prefix + "num-ctx' must be at least 2048.");
        }
        if (ollama.keepAlive().isBlank()) {
            throw new IllegalStateException("'" + prefix + "keep-alive' must not be blank.");
        }
        for (var ratio : java.util.Map.of("context-guard-ratio", ollama.contextGuardRatio(),
                "truncation-ratio", ollama.truncationRatio()).entrySet()) {
            if (!(ratio.getValue() > 0 && ratio.getValue() <= 1)) {
                throw new IllegalStateException("'" + prefix + ratio.getKey() + "' must be above 0 and at most 1.");
            }
        }
        if (llm.maxOutputTokens() >= ollama.numCtx() * ollama.contextGuardRatio()) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".max-output-tokens' leaves no room in the context "
                    + "window: it must be below num-ctx x context-guard-ratio.");
        }
        if (ollama.temperature() != null && ollama.temperature() < 0) {
            throw new IllegalStateException("'" + prefix + "temperature' must not be negative.");
        }
        var own = properties.pricing().providers().get("ollama");
        if (own != null && ((own.inputUsdPerMillion() != null && own.inputUsdPerMillion().signum() < 0)
                || (own.outputUsdPerMillion() != null && own.outputUsdPerMillion().signum() < 0))) {
            throw new IllegalStateException("The ollama prices (limely.assistant.pricing.providers.ollama) must "
                    + "not be negative.");
        }
    }
}
