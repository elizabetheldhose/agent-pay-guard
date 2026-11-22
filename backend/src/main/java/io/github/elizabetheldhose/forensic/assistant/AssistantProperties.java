package io.github.elizabetheldhose.forensic.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

/**
 * Limely Assistant settings.
 *
 * @param enabled               turns the assistant on; then agentKeyEncryptionKey is required
 * @param agentKeyEncryptionKey base64 of 32 random bytes (env LIMELY_AGENT_KEY_ENCRYPTION_KEY); production uses a KMS
 * @param gateBaseUrl           where the assistant calls the gate over HTTP; blank = this application's own port
 * @param devDemo               allow the scripted "Run demo script" endpoint (dev only)
 * @param reconcilerEnabled     background loop that resumes and closes tasks; tests switch it off and call tick()
 * @param dailyBudgetUsd        app-wide model spend allowed per calendar day (APP calls only)
 * @param budgetZone            the time zone whose midnight starts a new budget day
 */
@ConfigurationProperties("limely.assistant")
public record AssistantProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String agentKeyEncryptionKey,
        @DefaultValue("") String gateBaseUrl,
        @DefaultValue("15") int maxToolCalls,
        @DefaultValue("10") int tasksPerHour,
        @DefaultValue("false") boolean devDemo,
        @DefaultValue("true") boolean reconcilerEnabled,
        @DefaultValue Pricing pricing,
        @DefaultValue Llm llm,
        @DefaultValue Limits limits,
        @DefaultValue("2.00") BigDecimal dailyBudgetUsd,
        @DefaultValue("Asia/Kolkata") String budgetZone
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

    /**
     * Per-task safety caps. {@code defaults} apply to every provider; an entry in {@code providers}, keyed by
     * the provider name (for example "bedrock"), overrides only the fields it sets. Adding a provider later is
     * a new entry here and nothing else.
     */
    public record Limits(
            @DefaultValue Defaults defaults,
            Map<String, Override> providers
    ) {
        public Limits {
            providers = providers == null ? Map.of() : providers;
        }
    }

    /**
     * @param maxCalls           model calls per task (the intent call counts)
     * @param maxTotalTokens     input plus output tokens per task; checked before each call
     * @param maxDuration        active running time per task (time waiting for the user does not count)
     * @param maxPaymentRequests payment requests the model may make per task
     * @param callTimeout        one model call may take at most this long
     * @param retryBaseDelay     first backoff after a throttled call; doubles each time, with jitter
     * @param retryMaxDelay      upper bound for one backoff
     */
    public record Defaults(
            @DefaultValue("12") int maxCalls,
            @DefaultValue("60000") long maxTotalTokens,
            @DefaultValue("PT90S") Duration maxDuration,
            @DefaultValue("1") int maxPaymentRequests,
            @DefaultValue("PT30S") Duration callTimeout,
            @DefaultValue("PT0.5S") Duration retryBaseDelay,
            @DefaultValue("PT4S") Duration retryMaxDelay
    ) {}

    /** A provider's overrides; a field left unset falls back to {@link Defaults}. */
    public record Override(
            Integer maxCalls,
            Long maxTotalTokens,
            Duration maxDuration,
            Integer maxPaymentRequests,
            Duration callTimeout,
            Duration retryBaseDelay,
            Duration retryMaxDelay
    ) {}
}
