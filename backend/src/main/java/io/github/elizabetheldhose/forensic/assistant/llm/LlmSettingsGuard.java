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
        if (!"scripted".equals(llm.provider()) && !llm.bedrock()) {
            throw new IllegalStateException("'" + RETIRED_KEY + ".provider' must be 'scripted' or 'bedrock', not '"
                    + llm.provider() + "'.");
        }
        // The safety caps for the active provider, the daily budget and its time zone must be usable.
        LlmLimits.resolve(properties.limits(), llm.provider());
        LlmLimits.budgetMicroUsd(properties);
        LlmLimits.zone(properties);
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
}
