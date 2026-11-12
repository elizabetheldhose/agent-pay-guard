package io.github.elizabetheldhose.forensic.assistant.llm;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmSettingsGuardTest {
    private static AssistantProperties props(String provider, String modelId, int maxOutput) {
        return new AssistantProperties(false, "", "", 15, java.time.Duration.ofSeconds(90), 10, false, true,
                new AssistantProperties.Pricing(java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.TEN),
                new AssistantProperties.Llm(provider, "", modelId, maxOutput));
    }

    private static MockEnvironment pricedEnv() {
        return new MockEnvironment()
                .withProperty(LlmSettingsGuard.INPUT_PRICE_KEY, "1.00")
                .withProperty(LlmSettingsGuard.OUTPUT_PRICE_KEY, "5.00");
    }

    @Test
    void theDefaultProviderIsScripted() {
        // Bound with no llm settings at all, the record's own defaults apply.
        var defaults = org.springframework.boot.context.properties.bind.Binder.get(
                        new MockEnvironment().withProperty("limely.assistant.enabled", "false"))
                .bind("limely.assistant", AssistantProperties.class).get();
        assertThat(defaults.llm().provider()).isEqualTo("scripted");
        assertThat(defaults.llm().bedrock()).isFalse();
        assertThat(defaults.llm().maxOutputTokens()).isEqualTo(1024);
    }

    @Test
    void scriptedNeedsNothingElse() {
        assertThatCode(() -> LlmSettingsGuard.validate(new MockEnvironment(), props("scripted", "", 1024))).doesNotThrowAnyException();
    }

    @Test
    void theRetiredSingleKeyFailsStartup() {
        MockEnvironment env = new MockEnvironment().withProperty("limely.assistant.llm", "bedrock");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(env, props("scripted", "", 1024)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no longer supported");
    }

    @Test
    void theNewKeysDoNotTripTheRetiredKeyCheck() {
        MockEnvironment env = pricedEnv().withProperty("limely.assistant.llm.provider", "bedrock");
        assertThatCode(() -> LlmSettingsGuard.validate(env, props("bedrock", "some-model", 1024))).doesNotThrowAnyException();
    }

    @Test
    void anUnknownProviderFailsStartup() {
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), props("bedrok", "", 1024)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("scripted' or 'bedrock");
    }

    @Test
    void bedrockNeedsAModelIdAndExplicitPrices() {
        assertThatThrownBy(() -> LlmSettingsGuard.validate(pricedEnv(), props("bedrock", "", 1024)))
                .hasMessageContaining("model-id");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), props("bedrock", "m", 1024)))
                .hasMessageContaining("input-usd-per-million");
        MockEnvironment onlyInput = new MockEnvironment().withProperty(LlmSettingsGuard.INPUT_PRICE_KEY, "1");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(onlyInput, props("bedrock", "m", 1024)))
                .hasMessageContaining("output-usd-per-million");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(pricedEnv(), props("bedrock", "m", 0)))
                .hasMessageContaining("max-output-tokens");
    }
}
