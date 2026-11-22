package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits.Caps;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Per-provider limits resolution and validation. No Spring context, no database. */
class LlmLimitsTest {
    private static AssistantProperties bind(MockEnvironment env) {
        return Binder.get(env).bind("limely.assistant", AssistantProperties.class).get();
    }

    private static MockEnvironment env() {
        return new MockEnvironment().withProperty("limely.assistant.enabled", "false");
    }

    @Test
    void theDefaultsAreTwelveCallsSixtyThousandTokensNinetySecondsOnePaymentThirtySecondTimeout() {
        AssistantProperties props = bind(env());
        for (String provider : new String[]{"bedrock", "scripted"}) {
            Caps caps = LlmLimits.resolve(props.limits(), provider);
            assertThat(caps.maxCalls()).isEqualTo(12);
            assertThat(caps.maxTotalTokens()).isEqualTo(60_000);
            assertThat(caps.maxDuration()).isEqualTo(Duration.ofSeconds(90));
            assertThat(caps.maxPaymentRequests()).isEqualTo(1);
            assertThat(caps.callTimeout()).isEqualTo(Duration.ofSeconds(30));
        }
    }

    @Test
    void aProviderEntryOverridesOnlyTheFieldsItSetsAndAnotherProviderIsUnaffected() {
        // Adding a provider later is configuration only.
        AssistantProperties props = bind(env()
                .withProperty("limely.assistant.limits.providers.ollama.call-timeout", "PT120S")
                .withProperty("limely.assistant.limits.providers.ollama.max-total-tokens", "200000"));

        Caps ollama = LlmLimits.resolve(props.limits(), "ollama");
        assertThat(ollama.callTimeout()).isEqualTo(Duration.ofSeconds(120));
        assertThat(ollama.maxTotalTokens()).isEqualTo(200_000);
        assertThat(ollama.maxCalls()).as("not set for ollama: the default").isEqualTo(12);
        assertThat(ollama.maxDuration()).isEqualTo(Duration.ofSeconds(90));

        Caps bedrock = LlmLimits.resolve(props.limits(), "bedrock");
        assertThat(bedrock.callTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(bedrock.maxTotalTokens()).isEqualTo(60_000);
    }

    @Test
    void theDefaultsThemselvesCanBeChanged() {
        AssistantProperties props = bind(env().withProperty("limely.assistant.limits.defaults.max-calls", "5"));
        assertThat(LlmLimits.resolve(props.limits(), "bedrock").maxCalls()).isEqualTo(5);
    }

    @Test
    void theDailyBudgetIsTwoDollarsInIndiaByDefault() {
        AssistantProperties props = bind(env());
        assertThat(LlmLimits.budgetMicroUsd(props)).isEqualTo(2_000_000);
        assertThat(LlmLimits.zone(props)).isEqualTo(ZoneId.of("Asia/Kolkata"));
        assertThat(LlmLimits.budgetMicroUsd(bind(env().withProperty("limely.assistant.daily-budget-usd", "0.5"))))
                .isEqualTo(500_000);
    }

    @Test
    void nonsenseValuesFailStartupInsteadOfBeingSilentlyIgnored() {
        assertThatThrownBy(() -> LlmLimits.resolve(
                bind(env().withProperty("limely.assistant.limits.providers.scripted.max-calls", "0")).limits(), "scripted"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("positive");
        assertThatThrownBy(() -> LlmLimits.resolve(
                bind(env().withProperty("limely.assistant.limits.defaults.call-timeout", "PT0S")).limits(), "bedrock"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> LlmLimits.zone(bind(env().withProperty("limely.assistant.budget-zone", "Mars/Olympus"))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("time zone");
        assertThatThrownBy(() -> LlmLimits.budgetMicroUsd(bind(env().withProperty("limely.assistant.daily-budget-usd", "0"))))
                .isInstanceOf(IllegalStateException.class);
    }
}
