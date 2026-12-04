package io.github.elizabetheldhose.forensic.config;

import io.github.elizabetheldhose.forensic.auth.otp.ConsoleOtpSender;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Profiles;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The startup guard of the hosted profiles (demo and prod) and the dev-only switches that must never reach them. */
class DeploymentGuardTest {
    private static final String SECRET_32 = "0123456789abcdef0123456789abcdef";

    private static MockEnvironment demo() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("demo");
        env.setProperty("spring.datasource.url", "jdbc:postgresql://db.example/limely");
        env.setProperty("spring.datasource.username", "limely");
        env.setProperty("spring.datasource.password", "not-a-default");
        env.setProperty("spring.data.redis.host", "redis.example");
        env.setProperty("limely.assistant.agent-key-encryption-key", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        env.setProperty("limely.demo.proxy-secret", SECRET_32);
        return env;
    }

    private static MockEnvironment prod() {
        MockEnvironment env = demo();
        env.setActiveProfiles("prod");
        env.setProperty("limely.auth.otp-secret", SECRET_32);
        env.setProperty("limely.payments.processor.base-url", "https://processor.example/v1");
        return env;
    }

    @Test
    void aCompleteDemoAndACompleteProdPass() {
        assertThat(DeploymentGuard.problems(demo())).isEmpty();
        assertThat(DeploymentGuard.problems(prod())).isEmpty();
    }

    @Test
    void otherProfilesAreNotChecked() {
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        dev.setProperty("limely.payments.manual-resolve.enabled", "true");
        dev.setProperty("limely.assistant.dev-demo", "true");
        MockEnvironment test = new MockEnvironment();
        test.setActiveProfiles("test");
        test.setProperty("limely.payments.manual-resolve.enabled", "true");

        assertThat(DeploymentGuard.problems(dev)).isEmpty();
        assertThat(DeploymentGuard.problems(test)).isEmpty();
        assertThat(DeploymentGuard.problems(new MockEnvironment())).isEmpty();
    }

    @Test
    void manualResolveCannotBeEnabledUnderDemoOrProd() {
        for (MockEnvironment env : List.of(demo(), prod())) {
            env.setProperty("limely.payments.manual-resolve.enabled", "true");
            assertThat(DeploymentGuard.problems(env)).singleElement().asString().contains("manual-resolve");
        }
    }

    @Test
    void theDevScriptCannotBeEnabledUnderDemoOrProd() {
        for (MockEnvironment env : List.of(demo(), prod())) {
            env.setProperty("limely.assistant.dev-demo", "true");
            assertThat(DeploymentGuard.problems(env)).singleElement().asString().contains("dev-demo");
        }
    }

    @Test
    void theDevProfileCannotBeCombinedWithDemoOrProd() {
        MockEnvironment both = demo();
        both.setActiveProfiles("dev", "demo");
        MockEnvironment prodAndDev = prod();
        prodAndDev.setActiveProfiles("prod", "dev");

        assertThat(DeploymentGuard.problems(both)).singleElement().asString().contains("'dev' profile");
        assertThat(DeploymentGuard.problems(prodAndDev)).singleElement().asString().contains("'dev' profile");
    }

    @Test
    void theDemoModelIsLockedToScripted() {
        for (String provider : List.of("bedrock", "ollama", "anything")) {
            MockEnvironment env = demo();
            env.setProperty("limely.assistant.llm.provider", provider);
            assertThat(DeploymentGuard.problems(env)).singleElement().asString().contains("must be 'scripted'");
        }
        MockEnvironment scripted = demo();
        scripted.setProperty("limely.assistant.llm.provider", "scripted");
        assertThat(DeploymentGuard.problems(scripted)).isEmpty();
    }

    @Test
    void everyMissingSecretIsNamedByItsEnvironmentVariableAndAllAreReportedTogether() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("demo");

        List<String> problems = DeploymentGuard.problems(env);

        assertThat(problems).hasSize(6);
        assertThat(String.join("\n", problems)).contains("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
                "SPRING_DATASOURCE_PASSWORD", "SPRING_DATA_REDIS_HOST", "LIMELY_ASSISTANT_AGENT_KEY_ENCRYPTION_KEY",
                "LIMELY_PROXY_SECRET");
    }

    @Test
    void aBlankValueCountsAsMissingAndAShortProxySecretIsRefused() {
        MockEnvironment env = demo();
        env.setProperty("spring.datasource.password", "   ");
        env.setProperty("limely.demo.proxy-secret", "short");

        assertThat(DeploymentGuard.problems(env)).hasSize(2);
    }

    @Test
    void prodAlsoNeedsTheOtpSecretAndARealProcessor() {
        MockEnvironment env = prod();
        env.setProperty("limely.auth.otp-secret", "too-short");
        env.setProperty("limely.payments.processor.base-url", "");

        assertThat(String.join("\n", DeploymentGuard.problems(env))).contains("LIMELY_OTP_SECRET")
                .contains("LIMELY_PAYMENTS_PROCESSOR_BASE_URL");
    }

    @Test
    void theDemoNeedsNeitherAnOtpSecretNorAProcessorUrl() {
        MockEnvironment env = demo();
        assertThat(env.getProperty("limely.auth.otp-secret")).isNull();
        assertThat(env.getProperty("limely.payments.processor.base-url")).isNull();
        assertThat(DeploymentGuard.problems(env)).isEmpty();
    }

    @Test
    void theConsoleOtpSenderExistsOnlyInPlainDevAndNeverInDemoOrProd() {
        String expression = ConsoleOtpSender.class.getAnnotation(Profile.class).value()[0];
        Profiles profiles = Profiles.of(expression);

        assertThat(accepts(profiles, "dev")).isTrue();
        assertThat(accepts(profiles, "dev", "demo")).isFalse();
        assertThat(accepts(profiles, "dev", "prod")).isFalse();
        assertThat(accepts(profiles, "demo")).isFalse();
        assertThat(accepts(profiles, "prod")).isFalse();
        assertThat(accepts(profiles, "test")).isFalse();
        assertThat(accepts(profiles)).isFalse();
    }

    private static boolean accepts(Profiles profiles, String... active) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(active);
        return env.acceptsProfiles(profiles);
    }
}
