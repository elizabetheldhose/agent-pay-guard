package io.github.elizabetheldhose.forensic.assistant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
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
            @DefaultValue("1024") int maxOutputTokens,
            @DefaultValue Ollama ollama
    ) {
        @ConstructorBinding
        public Llm {
        }

        public Llm(String provider, String region, String modelId, int maxOutputTokens) {
            this(provider, region, modelId, maxOutputTokens, new Ollama(null, 16384, null, 0.85, 0.95, null, null));
        }

        public boolean bedrock() {
            return "bedrock".equals(provider);
        }

        public boolean usesOllama() {
            return "ollama".equals(provider);
        }
    }

    /**
     * Settings for provider {@code ollama}; the model name is {@code llm.model-id}.
     *
     * @param baseUrl           where Ollama listens
     * @param numCtx            context window sent with every request; keep it constant, a change reloads the model
     * @param keepAlive         how long Ollama keeps the model loaded after a call (for example 10m)
     * @param contextGuardRatio a request is not sent when (estimated prompt tokens + max-output-tokens) reaches
     *                          this share of numCtx
     * @param truncationRatio   a reply is discarded when the prompt tokens Ollama reports reach this share of numCtx
     * @param temperature       sent only when set
     * @param seed              sent only when set
     */
    public record Ollama(
            @DefaultValue("http://localhost:11434") String baseUrl,
            @DefaultValue("16384") int numCtx,
            @DefaultValue("10m") String keepAlive,
            @DefaultValue("0.85") double contextGuardRatio,
            @DefaultValue("0.95") double truncationRatio,
            Double temperature,
            Integer seed
    ) {
        public Ollama {
            baseUrl = baseUrl == null ? "http://localhost:11434" : baseUrl;
            keepAlive = keepAlive == null ? "10m" : keepAlive;
        }
    }

    /**
     * Model prices in USD per million tokens (Bedrock bills in USD); inrPerUsd is for display only.
     * {@code providers} holds per-provider prices that replace the two global ones; for {@code ollama}, with no
     * entry, both are 0 (a local model costs nothing).
     */
    public record Pricing(
            @DefaultValue("3.00") BigDecimal inputUsdPerMillion,
            @DefaultValue("15.00") BigDecimal outputUsdPerMillion,
            @DefaultValue("85") BigDecimal inrPerUsd,
            Map<String, Price> providers
    ) {
        @ConstructorBinding
        public Pricing {
            providers = providers == null ? Map.of() : providers;
        }

        public Pricing(BigDecimal inputUsdPerMillion, BigDecimal outputUsdPerMillion, BigDecimal inrPerUsd) {
            this(inputUsdPerMillion, outputUsdPerMillion, inrPerUsd, null);
        }
    }

    /** One provider's prices; a value left unset falls back to the provider's built-in price, else the global one. */
    public record Price(BigDecimal inputUsdPerMillion, BigDecimal outputUsdPerMillion) {}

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
