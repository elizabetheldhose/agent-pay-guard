package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Estimated model cost. Prices are USD per million tokens, so tokens x price is exactly
 * millionths of a dollar (micro-USD). The rupee figure is for display only, at a configured rate.
 *
 * <p>Prices are those of the configured provider: its entry under {@code pricing.providers}, else (for
 * {@code ollama}) zero, else the global prices.</p>
 */
@Component
public class CostEstimator {
    private final BigDecimal inputUsdPerMillion;
    private final BigDecimal outputUsdPerMillion;
    private final BigDecimal inrPerUsd;

    public CostEstimator(AssistantProperties properties) {
        AssistantProperties.Pricing pricing = properties.pricing();
        String provider = properties.llm().provider();
        AssistantProperties.Price own = pricing.providers().get(provider);
        boolean free = properties.llm().usesOllama();
        this.inputUsdPerMillion = pick(own == null ? null : own.inputUsdPerMillion(), free, pricing.inputUsdPerMillion());
        this.outputUsdPerMillion = pick(own == null ? null : own.outputUsdPerMillion(), free, pricing.outputUsdPerMillion());
        this.inrPerUsd = pricing.inrPerUsd();
    }

    private static BigDecimal pick(BigDecimal own, boolean free, BigDecimal global) {
        if (own != null) {
            return own;
        }
        return free ? BigDecimal.ZERO : global;
    }

    public long microUsd(long inputTokens, long outputTokens) {
        return BigDecimal.valueOf(inputTokens).multiply(inputUsdPerMillion)
                .add(BigDecimal.valueOf(outputTokens).multiply(outputUsdPerMillion))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** Display value in rupees with 4 decimals, converted at the configured rate. */
    public String inr(long microUsd) {
        return BigDecimal.valueOf(microUsd).multiply(inrPerUsd)
                .divide(BigDecimal.valueOf(1_000_000), 4, RoundingMode.HALF_UP).toPlainString();
    }
}
