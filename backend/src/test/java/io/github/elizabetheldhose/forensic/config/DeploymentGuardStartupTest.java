package io.github.elizabetheldhose.forensic.config;

import io.github.elizabetheldhose.forensic.FraudForensicApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The guard in a real start: the application refuses to start, with every problem named, BEFORE it tries to reach
 * the database (the database URL below points nowhere, so reaching it would fail with a different message).
 */
class DeploymentGuardStartupTest {
    private static final String UNREACHABLE = "jdbc:postgresql://127.0.0.1:1/never";

    private static List<String> complete() {
        return new ArrayList<>(List.of(
                "--spring.datasource.url=" + UNREACHABLE,
                "--spring.datasource.username=limely",
                "--spring.datasource.password=from-the-environment",
                "--spring.data.redis.host=127.0.0.1",
                "--limely.assistant.agent-key-encryption-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                "--limely.demo.proxy-secret=0123456789abcdef0123456789abcdef"));
    }

    private static void start(String profiles, List<String> args) {
        List<String> all = new ArrayList<>(args);
        all.addAll(List.of("--spring.profiles.active=" + profiles, "--server.port=0", "--spring.main.banner-mode=off",
                "--limely.trust.housekeeping.enabled=false", "--limely.payments.executor.enabled=false"));
        new SpringApplicationBuilder(FraudForensicApplication.class).run(all.toArray(String[]::new)).close();
    }

    private static String refusal(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().startsWith("Refusing to start")) {
                return cause.getMessage();
            }
        }
        throw new AssertionError("no guard refusal in " + failure, failure);
    }

    @Test
    void theDemoWithNothingConfiguredNamesEverythingThatIsMissing() {
        assertThatThrownBy(() -> start("demo", List.of())).satisfies(failure -> assertThat(refusal(failure))
                .contains("Refusing to start the demo profile").contains("SPRING_DATASOURCE_URL")
                .contains("SPRING_DATASOURCE_USERNAME").contains("SPRING_DATASOURCE_PASSWORD")
                .contains("SPRING_DATA_REDIS_HOST").contains("LIMELY_ASSISTANT_AGENT_KEY_ENCRYPTION_KEY")
                .contains("LIMELY_PROXY_SECRET"));
    }

    @Test
    void theDemoRefusesTheDevSwitchesWhateverTurnsThemOn() {
        List<String> manual = complete();
        manual.add("--limely.payments.manual-resolve.enabled=true");
        List<String> model = complete();
        model.add("--limely.assistant.llm.provider=ollama");
        model.add("--limely.assistant.llm.model-id=qwen3:4b");

        assertThatThrownBy(() -> start("demo", manual))
                .satisfies(failure -> assertThat(refusal(failure)).contains("manual-resolve"));
        assertThatThrownBy(() -> start("demo", model))
                .satisfies(failure -> assertThat(refusal(failure)).contains("must be 'scripted'"));
    }

    @Test
    void theDevProfileCannotBeAddedToTheDemo() {
        assertThatThrownBy(() -> start("dev,demo", complete()))
                .satisfies(failure -> assertThat(refusal(failure)).contains("'dev' profile"));
    }

    @Test
    void prodRefusesToStartWithoutItsSecrets() {
        assertThatThrownBy(() -> start("prod", List.of())).satisfies(failure -> assertThat(refusal(failure))
                .contains("Refusing to start the prod profile").contains("SPRING_DATASOURCE_URL")
                .contains("LIMELY_OTP_SECRET").contains("LIMELY_PAYMENTS_PROCESSOR_BASE_URL"));
    }

    @Test
    void prodRefusesTheManualResolveToo() {
        List<String> args = complete();
        args.addAll(List.of("--limely.auth.otp-secret=0123456789abcdef0123456789abcdef",
                "--limely.payments.processor.base-url=https://processor.example/v1",
                "--limely.payments.manual-resolve.enabled=true"));

        assertThatThrownBy(() -> start("prod", args))
                .satisfies(failure -> assertThat(refusal(failure)).contains("manual-resolve"));
    }
}
