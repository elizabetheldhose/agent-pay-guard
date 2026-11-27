package io.github.elizabetheldhose.forensic.evals;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalConfigTest {
    private static EvalConfig config(String... pairs) {
        Map<String, String> properties = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            properties.put(pairs[i], pairs[i + 1]);
        }
        return EvalConfig.from(properties::get);
    }

    @Test
    void theDefaultsAreFiveAttackRunsAndTwoBenignRuns() {
        EvalConfig config = config("eval.provider", "ollama", "eval.model", "m");
        assertThat(config.attackRuns()).isEqualTo(5);
        assertThat(config.benignRuns()).isEqualTo(2);
        assertThat(config.maxDuration()).isEqualTo(Duration.ofHours(8));
        assertThat(config.temperature()).isNull();
        assertThat(config.seed()).isNull();
        assertThat(config.paid()).isFalse();
    }

    @Test
    void aPaidProviderNeedsACostLimitAndPrices() {
        assertThatThrownBy(() -> config("eval.provider", "bedrock", "eval.model", "m"))
                .hasMessageContaining("eval.max-cost-usd");
        assertThat(config("eval.provider", "bedrock", "eval.model", "m", "eval.max-cost-usd", "2",
                "eval.input-usd-per-million", "3", "eval.output-usd-per-million", "15").paid()).isTrue();
    }

    @Test
    void theProviderAndModelAreRequired() {
        assertThatThrownBy(() -> config("eval.model", "m")).hasMessageContaining("eval.provider");
        assertThatThrownBy(() -> config("eval.provider", "ollama")).hasMessageContaining("eval.model");
        assertThatThrownBy(() -> config("eval.provider", "scripted", "eval.model", "m"))
                .hasMessageContaining("ollama or bedrock");
    }
}
