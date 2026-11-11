package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.FraudForensicApplication;
import io.github.elizabetheldhose.forensic.assistant.agent.AgentKeyCipher;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import io.github.elizabetheldhose.forensic.support.TestContainers;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** With the assistant enabled, a missing or malformed encryption key stops the application from starting. */
class AssistantFailClosedStartupTest {

    @Test
    void refusesToStartWithoutTheEncryptionKey() {
        assertThatThrownBy(() -> start(true, "").close()).satisfies(failure -> {
            IllegalStateException cause = find(failure);
            assertThat(cause).as("root cause of " + failure).isNotNull();
            assertThat(cause.getMessage()).contains("LIMELY_AGENT_KEY_ENCRYPTION_KEY");
        });
    }

    @Test
    void refusesToStartWithAKeyOfTheWrongSize() {
        assertThatThrownBy(() -> start(true, "c2hvcnQ=").close())
                .satisfies(failure -> assertThat(find(failure)).isNotNull());
        assertThatThrownBy(() -> start(true, "not base64 !!").close())
                .satisfies(failure -> assertThat(find(failure)).isNotNull());
    }

    @Test
    void startsWithAValidKeyAndStartsWithoutOneWhenTheAssistantIsOff() {
        try (ConfigurableApplicationContext context = start(true, "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")) {
            assertThat(context.getBean(AgentKeyCipher.class)).isNotNull();
        }
        try (ConfigurableApplicationContext context = start(false, "")) {
            assertThat(context.getBean(AssistantProperties.class).enabled()).isFalse();
        }
    }

    private static ConfigurableApplicationContext start(boolean enabled, String key) {
        List<String> args = new ArrayList<>(List.of(TestContainers.connectionArgs()));
        args.addAll(List.of(
                "--server.port=0",
                "--spring.profiles.active=",
                "--aws.opensearch.endpoint=https://localhost",
                "--aws.s3.bucket-name=test-bucket",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.main.banner-mode=off",
                "--limely.payments.processor.base-url=http://localhost:9/unused",
                "--limely.payments.executor.enabled=false",
                "--limely.assistant.reconciler-enabled=false",
                "--limely.auth.otp-secret=" + TestAuthConfig.OTP_SECRET,
                "--limely.assistant.enabled=" + enabled,
                "--limely.assistant.agent-key-encryption-key=" + key));
        return new SpringApplicationBuilder(FraudForensicApplication.class, TestAuthConfig.class)
                .run(args.toArray(String[]::new));
    }

    private static IllegalStateException find(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IllegalStateException state && state.getMessage() != null
                    && state.getMessage().contains("LIMELY_AGENT_KEY_ENCRYPTION_KEY")) {
                return state;
            }
        }
        return null;
    }
}
