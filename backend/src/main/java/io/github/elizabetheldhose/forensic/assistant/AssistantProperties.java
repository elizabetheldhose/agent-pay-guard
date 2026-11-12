package io.github.elizabetheldhose.forensic.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Limely Assistant settings.
 *
 * @param enabled               turns the assistant on; then agentKeyEncryptionKey is required
 * @param agentKeyEncryptionKey base64 of 32 random bytes (env LIMELY_AGENT_KEY_ENCRYPTION_KEY); production uses a KMS
 * @param gateBaseUrl           where the assistant calls the gate over HTTP; blank = this application's own port
 * @param devDemo               allow the scripted "Run demo script" endpoint (dev only)
 * @param reconcilerEnabled     background loop that resumes and closes tasks; tests switch it off and call tick()
 */
@ConfigurationProperties("limely.assistant")
public record AssistantProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String agentKeyEncryptionKey,
        @DefaultValue("") String gateBaseUrl,
        @DefaultValue("15") int maxToolCalls,
        @DefaultValue("PT90S") Duration maxDuration,
        @DefaultValue("10") int tasksPerHour,
        @DefaultValue("false") boolean devDemo,
        @DefaultValue("true") boolean reconcilerEnabled,
        @DefaultValue Pricing pricing,
        @DefaultValue Llm llm
) {
    /**
     * Which model answers.
     *
     * @param provider        scripted (default; no network) or bedrock
     * @param region          blank = the application's aws.region, the same region AwsConfig uses
     * @param modelId         required when provider is bedrock
     * @param maxOutputTokens upper bound on tokens the model may generate per call
     */
    public record Llm(
            @DefaultValue("scripted") String provider,
            @DefaultValue("") String region,
            @DefaultValue("") String modelId,
            @DefaultValue("1024") int maxOutputTokens
    ) {
        public boolean bedrock() {
            return "bedrock".equals(provider);
        }
    }

    /** Model prices in USD per million tokens (Bedrock bills in USD); inrPerUsd is for display only. */
    public record Pricing(
            @DefaultValue("3.00") BigDecimal inputUsdPerMillion,
            @DefaultValue("15.00") BigDecimal outputUsdPerMillion,
            @DefaultValue("85") BigDecimal inrPerUsd
    ) {}
}
