package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties.Defaults;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties.Override;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.ZoneId;
import java.util.OptionalLong;

/** The safety caps that apply to the configured provider, plus the app-wide daily budget. */
@Component
public class LlmLimits {
    /** Resolved caps for one provider. */
    public record Caps(int maxCalls, long maxTotalTokens, Duration maxDuration, int maxPaymentRequests,
                       Duration callTimeout, Duration retryBaseDelay, Duration retryMaxDelay) {}

    private final Caps caps;
    private final long dailyBudgetMicroUsd;
    private final ZoneId budgetZone;
    private final OptionalLong contextGuardTokens;

    public LlmLimits(AssistantProperties properties) {
        this.caps = resolve(properties.limits(), properties.llm().provider());
        this.dailyBudgetMicroUsd = budgetMicroUsd(properties);
        this.budgetZone = zone(properties);
        AssistantProperties.Ollama ollama = properties.llm().ollama();
        this.contextGuardTokens = properties.llm().usesOllama()
                ? OptionalLong.of((long) Math.floor(ollama.numCtx() * ollama.contextGuardRatio()))
                : OptionalLong.empty();
    }

    /**
     * For a provider with a fixed context window: the most (estimated prompt tokens + max-output-tokens) a request
     * may reach before it is refused instead of sent. Empty for providers without one.
     */
    public OptionalLong contextGuardTokens() {
        return contextGuardTokens;
    }

    /** Defaults, overridden field by field by the provider's own entry (if any). Fails on a non-positive value. */
    public static Caps resolve(AssistantProperties.Limits limits, String provider) {
        Defaults d = limits.defaults();
        Override o = limits.providers().get(provider);
        Caps caps = new Caps(
                pick(o == null ? null : o.maxCalls(), d.maxCalls()),
                pick(o == null ? null : o.maxTotalTokens(), d.maxTotalTokens()),
                pick(o == null ? null : o.maxDuration(), d.maxDuration()),
                pick(o == null ? null : o.maxPaymentRequests(), d.maxPaymentRequests()),
                pick(o == null ? null : o.callTimeout(), d.callTimeout()),
                pick(o == null ? null : o.retryBaseDelay(), d.retryBaseDelay()),
                pick(o == null ? null : o.retryMaxDelay(), d.retryMaxDelay()));
        if (caps.maxCalls() <= 0 || caps.maxTotalTokens() <= 0 || caps.maxPaymentRequests() <= 0
                || caps.maxDuration().isZero() || caps.maxDuration().isNegative()
                || caps.callTimeout().isZero() || caps.callTimeout().isNegative()
                || caps.retryBaseDelay().isNegative() || caps.retryMaxDelay().isNegative()) {
            throw new IllegalStateException("The limits for provider '" + provider
                    + "' (limely.assistant.limits) must all be positive.");
        }
        return caps;
    }

    private static <T> T pick(T override, T fallback) {
        return override != null ? override : fallback;
    }

    public static long budgetMicroUsd(AssistantProperties properties) {
        BigDecimal usd = properties.dailyBudgetUsd();
        if (usd == null || usd.signum() <= 0) {
            throw new IllegalStateException("'limely.assistant.daily-budget-usd' must be positive.");
        }
        return usd.movePointRight(6).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public static ZoneId zone(AssistantProperties properties) {
        try {
            return ZoneId.of(properties.budgetZone());
        } catch (java.time.DateTimeException e) {
            throw new IllegalStateException("'limely.assistant.budget-zone' is not a valid time zone: "
                    + properties.budgetZone());
        }
    }

    public Caps caps() {
        return caps;
    }

    public long dailyBudgetMicroUsd() {
        return dailyBudgetMicroUsd;
    }

    public ZoneId budgetZone() {
        return budgetZone;
    }
}
