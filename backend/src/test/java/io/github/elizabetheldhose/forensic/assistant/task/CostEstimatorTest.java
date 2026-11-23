package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** Prices are those of the configured provider. No Spring context, no database. */
class CostEstimatorTest {
    private static AssistantProperties bind(MockEnvironment env) {
        // Something must be set under the prefix for the binder to build the record from its defaults.
        env.withProperty("limely.assistant.enabled", "false");
        return Binder.get(env).bind("limely.assistant", AssistantProperties.class).get();
    }

    @Test
    void theGlobalPricesApplyToScriptedAndBedrock() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("limely.assistant.llm.provider", "bedrock")
                .withProperty("limely.assistant.pricing.input-usd-per-million", "1.00")
                .withProperty("limely.assistant.pricing.output-usd-per-million", "5.00");
        assertThat(new CostEstimator(bind(env)).microUsd(1_000, 2_000)).isEqualTo(1_000 * 1 + 2_000 * 5);
        assertThat(new CostEstimator(bind(new MockEnvironment())).microUsd(1_000, 1_000))
                .as("scripted: the built-in 3 / 15").isEqualTo(1_000 * 3 + 1_000 * 15);
    }

    @Test
    void ollamaIsFreeWithOrWithoutAnEntry() {
        MockEnvironment none = new MockEnvironment().withProperty("limely.assistant.llm.provider", "ollama");
        assertThat(new CostEstimator(bind(none)).microUsd(5_000_000, 5_000_000)).isZero();
        MockEnvironment zero = new MockEnvironment()
                .withProperty("limely.assistant.llm.provider", "ollama")
                .withProperty("limely.assistant.pricing.providers.ollama.input-usd-per-million", "0")
                .withProperty("limely.assistant.pricing.providers.ollama.output-usd-per-million", "0");
        assertThat(new CostEstimator(bind(zero)).microUsd(5_000_000, 5_000_000)).isZero();
    }

    @Test
    void aProviderEntryReplacesTheGlobalPricesForThatProviderOnly() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("limely.assistant.llm.provider", "bedrock")
                .withProperty("limely.assistant.pricing.input-usd-per-million", "1.00")
                .withProperty("limely.assistant.pricing.output-usd-per-million", "5.00")
                .withProperty("limely.assistant.pricing.providers.ollama.input-usd-per-million", "0");
        assertThat(new CostEstimator(bind(env)).microUsd(1_000, 1_000)).as("bedrock is untouched")
                .isEqualTo(1_000 + 5_000);
    }

    @Test
    void theContextGuardExistsOnlyForOllamaAndLeavesRoomForTheReply() {
        AssistantProperties ollama = bind(new MockEnvironment().withProperty("limely.assistant.llm.provider", "ollama"));
        assertThat(new LlmLimits(ollama).contextGuardTokens()).hasValue(13_926);   // floor(16384 x 0.85)
        AssistantProperties bedrock = bind(new MockEnvironment().withProperty("limely.assistant.llm.provider", "bedrock"));
        assertThat(new LlmLimits(bedrock).contextGuardTokens()).isEmpty();
        assertThat(new LlmLimits(bind(new MockEnvironment())).contextGuardTokens()).isEmpty();
    }
}
