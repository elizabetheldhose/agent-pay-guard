package io.github.elizabetheldhose.forensic.assistant.llm;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmSettingsGuardTest {
    private static AssistantProperties props(String provider, String modelId, int maxOutput) {
        return new AssistantProperties(false, "", "", 15, 10, false, true,
                new AssistantProperties.Pricing(java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.TEN),
                new AssistantProperties.Llm(provider, "", modelId, maxOutput),
                new AssistantProperties.Limits(new AssistantProperties.Defaults(12, 60_000L,
                        java.time.Duration.ofSeconds(90), 1, java.time.Duration.ofSeconds(30),
                        java.time.Duration.ofMillis(500), java.time.Duration.ofSeconds(4)), null),
                new java.math.BigDecimal("2.00"), "Asia/Kolkata");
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
    void unusableSafetyCapsFailStartup() {
        AssistantProperties ok = props("scripted", "", 1024);
        AssistantProperties zeroCalls = new AssistantProperties(ok.enabled(), "", "", 15, 10, false, true, ok.pricing(),
                ok.llm(), new AssistantProperties.Limits(new AssistantProperties.Defaults(0, 60_000L,
                java.time.Duration.ofSeconds(90), 1, java.time.Duration.ofSeconds(30),
                java.time.Duration.ofMillis(500), java.time.Duration.ofSeconds(4)), null),
                new java.math.BigDecimal("2.00"), "Asia/Kolkata");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), zeroCalls))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("positive");
        AssistantProperties badZone = new AssistantProperties(ok.enabled(), "", "", 15, 10, false, true, ok.pricing(),
                ok.llm(), ok.limits(), new java.math.BigDecimal("2.00"), "Not/AZone");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), badZone))
                .hasMessageContaining("time zone");
    }

    private static AssistantProperties ollama(String modelId, int maxOutput, AssistantProperties.Ollama ollama) {
        AssistantProperties base = props("ollama", modelId, maxOutput);
        return new AssistantProperties(false, "", "", 15, 10, false, true, base.pricing(),
                new AssistantProperties.Llm("ollama", "", modelId, maxOutput, ollama), base.limits(),
                new java.math.BigDecimal("2.00"), "Asia/Kolkata");
    }

    private static AssistantProperties.Ollama ollamaSettings(String url, int numCtx, String keepAlive, double guard,
                                                             double truncation) {
        return new AssistantProperties.Ollama(url, numCtx, keepAlive, guard, truncation, null, null);
    }

    @Test
    void ollamaNeedsAModelButNoPricesAndNoCredentials() {
        var good = ollamaSettings("http://localhost:11434", 16384, "10m", 0.85, 0.95);
        assertThatCode(() -> LlmSettingsGuard.validate(new MockEnvironment(), ollama("qwen3:4b-instruct-2507-q4_K_M", 1024, good)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), ollama("", 1024, good)))
                .hasMessageContaining("model-id");
    }

    @Test
    void unusableOllamaSettingsFailStartup() {
        var ok = ollamaSettings("http://localhost:11434", 16384, "10m", 0.85, 0.95);
        String model = "m";
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("localhost:11434", 16384, "10m", 0.85, 0.95))))
                .hasMessageContaining("base-url");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("ftp://localhost", 16384, "10m", 0.85, 0.95))))
                .hasMessageContaining("base-url");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("http://localhost:11434", 512, "10m", 0.85, 0.95))))
                .hasMessageContaining("num-ctx");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("http://localhost:11434", 16384, " ", 0.85, 0.95))))
                .hasMessageContaining("keep-alive");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("http://localhost:11434", 16384, "10m", 0, 0.95))))
                .hasMessageContaining("context-guard-ratio");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(),
                ollama(model, 1024, ollamaSettings("http://localhost:11434", 16384, "10m", 0.85, 1.5))))
                .hasMessageContaining("truncation-ratio");
        // The reply budget alone must fit under the guard, or every request would be refused.
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), ollama(model, 14_000, ok)))
                .hasMessageContaining("max-output-tokens");
        assertThatThrownBy(() -> LlmSettingsGuard.validate(new MockEnvironment(), ollama(model, 0, ok)))
                .hasMessageContaining("max-output-tokens");
    }

    @Test
    void ollamaSettingsBindWithTheirDefaultsAndNoTemperatureOrSeed() {
        var bound = org.springframework.boot.context.properties.bind.Binder.get(new MockEnvironment()
                        .withProperty("limely.assistant.llm.provider", "ollama")
                        .withProperty("limely.assistant.pricing.providers.ollama.input-usd-per-million", "0"))
                .bind("limely.assistant", AssistantProperties.class).get();
        var o = bound.llm().ollama();
        assertThat(bound.llm().usesOllama()).isTrue();
        assertThat(o.baseUrl()).isEqualTo("http://localhost:11434");
        assertThat(o.numCtx()).isEqualTo(16384);
        assertThat(o.keepAlive()).isEqualTo("10m");
        assertThat(o.contextGuardRatio()).isEqualTo(0.85);
        assertThat(o.truncationRatio()).isEqualTo(0.95);
        assertThat(o.temperature()).as("no default").isNull();
        assertThat(o.seed()).as("no default").isNull();
        assertThat(bound.pricing().providers().get("ollama").inputUsdPerMillion()).isEqualByComparingTo("0");

        var set = org.springframework.boot.context.properties.bind.Binder.get(new MockEnvironment()
                        .withProperty("limely.assistant.llm.ollama.temperature", "0")
                        .withProperty("limely.assistant.llm.ollama.seed", "42"))
                .bind("limely.assistant", AssistantProperties.class).get();
        assertThat(set.llm().ollama().temperature()).isEqualTo(0.0);
        assertThat(set.llm().ollama().seed()).isEqualTo(42);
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
