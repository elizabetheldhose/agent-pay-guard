package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Estimated model cost. Prices are USD per million tokens, so tokens x price is exactly
 * millionths of a dollar (micro-USD). The rupee figure is for display only, at a configured rate.
 */
@Component
public class CostEstimator {
    private final AssistantProperties.Pricing pricing;

    public CostEstimator(AssistantProperties properties) {
        this.pricing = properties.pricing();
    }

    public long microUsd(long inputTokens, long outputTokens) {
        return BigDecimal.valueOf(inputTokens).multiply(pricing.inputUsdPerMillion())
                .add(BigDecimal.valueOf(outputTokens).multiply(pricing.outputUsdPerMillion()))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** Display value in rupees with 4 decimals, converted at the configured rate. */
    public String inr(long microUsd) {
        return BigDecimal.valueOf(microUsd).multiply(pricing.inrPerUsd())
                .divide(BigDecimal.valueOf(1_000_000), 4, RoundingMode.HALF_UP).toPlainString();
    }
}
