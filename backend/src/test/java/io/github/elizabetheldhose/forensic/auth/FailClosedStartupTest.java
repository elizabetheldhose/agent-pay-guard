package io.github.elizabetheldhose.forensic.auth;

import io.github.elizabetheldhose.forensic.FraudForensicApplication;
import io.github.elizabetheldhose.forensic.auth.otp.OtpSender;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import io.github.elizabetheldhose.forensic.support.TestContainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Sign-in fails closed: outside the dev profile there is no {@link OtpSender}, and the application
 * must refuse to start rather than run without a way to deliver codes. Each case boots the real
 * application against the shared containers, so the only thing that differs is the one setting.
 */
class FailClosedStartupTest {

    @Test
    void refusesToStartWithoutAnOtpSender() {
        assertThatThrownBy(() -> start(false, TestAuthConfig.OTP_SECRET).close())
                .satisfies(failure -> {
                    NoSuchBeanDefinitionException missing = find(failure, NoSuchBeanDefinitionException.class);
                    assertThat(missing).as("root cause of " + failure).isNotNull();
                    assertThat(missing.getBeanType()).isEqualTo(OtpSender.class);
                });
    }

    @Test
    void refusesToStartWithoutAnOtpSecret() {
        assertThatThrownBy(() -> start(true, "").close())
                .satisfies(failure -> {
                    BindValidationException invalid = find(failure, BindValidationException.class);
                    assertThat(invalid).as("root cause of " + failure).isNotNull();
                    assertThat(invalid.getMessage()).contains("otp-secret");
                });
        assertThatThrownBy(() -> start(true, "too-short").close())
                .satisfies(failure -> assertThat(find(failure, BindValidationException.class)).isNotNull());
    }

    /** Control: with a sender and a secret the same configuration starts. */
    @Test
    void startsWithASenderAndASecret() {
        try (ConfigurableApplicationContext context = start(true, TestAuthConfig.OTP_SECRET)) {
            assertThat(context.getBean(OtpSender.class)).isNotNull();
        }
    }

    private static ConfigurableApplicationContext start(boolean withSender, String secret) {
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
                "--limely.auth.otp-secret=" + secret));
        SpringApplicationBuilder builder = withSender
                ? new SpringApplicationBuilder(FraudForensicApplication.class, TestAuthConfig.class)
                : new SpringApplicationBuilder(FraudForensicApplication.class);
        return builder.run(args.toArray(String[]::new));
    }

    private static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }
}
