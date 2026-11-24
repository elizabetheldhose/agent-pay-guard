package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The circuit breaker's state machine and the configurable executor settings, without a database. */
class PaymentUnitTest {
    private final MutableClock clock = new MutableClock();

    @Test
    void breakerOpensAfterTheThresholdOfConsecutiveFailuresAndClosesAfterItsPause() {
        clock.set(Instant.parse("2026-06-10T06:00:00Z"));
        ProcessorCircuitBreaker breaker = new ProcessorCircuitBreaker(5, Duration.ofSeconds(30), clock);

        for (int i = 0; i < 4; i++) {
            breaker.record(true);
        }
        assertThat(breaker.chargesAllowed()).as("4 failures: still closed").isTrue();

        breaker.record(true);
        assertThat(breaker.chargesAllowed()).as("5th consecutive failure opens it").isFalse();
        assertThat(breaker.openUntil()).isEqualTo(Instant.parse("2026-06-10T06:00:30Z"));

        clock.set(Instant.parse("2026-06-10T06:00:29Z"));
        assertThat(breaker.chargesAllowed()).isFalse();

        clock.set(Instant.parse("2026-06-10T06:00:30Z"));
        assertThat(breaker.chargesAllowed()).as("closed once the pause is over").isTrue();
        assertThat(breaker.openUntil()).isNull();

        for (int i = 0; i < 4; i++) {
            breaker.record(true);
        }
        assertThat(breaker.chargesAllowed()).as("counting started again from zero").isTrue();
    }

    @Test
    void aSuccessResetsTheCountSoOnlyConsecutiveFailuresOpenIt() {
        ProcessorCircuitBreaker breaker = new ProcessorCircuitBreaker(3, Duration.ofSeconds(30), clock);

        for (int i = 0; i < 10; i++) {
            breaker.record(true);
            breaker.record(true);
            breaker.record(false);
        }

        assertThat(breaker.chargesAllowed()).isTrue();
    }

    @Test
    void callsAlreadyInFlightDoNotExtendAnOpenBreaker() {
        clock.set(Instant.parse("2026-06-10T06:00:00Z"));
        ProcessorCircuitBreaker breaker = new ProcessorCircuitBreaker(2, Duration.ofSeconds(30), clock);
        breaker.record(true);
        breaker.record(true);
        Instant until = breaker.openUntil();

        clock.set(Instant.parse("2026-06-10T06:00:10Z"));
        breaker.record(true);

        assertThat(breaker.openUntil()).isEqualTo(until);
    }

    @Test
    void maxTriesBackoffCapAndLeaseAreConfigurable() {
        var defaults = bind(Map.of("limely.payments.processor.base-url", "https://p.example/v1"));
        assertThat(defaults.executor().maxTries()).isEqualTo(8);
        assertThat(defaults.executor().backoffCap()).isEqualTo(Duration.ofSeconds(60));
        assertThat(defaults.executor().leaseDuration()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.processor().readTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(defaults.executor().breakerThreshold()).isEqualTo(5);
        assertThat(defaults.executor().breakerOpenFor()).isEqualTo(Duration.ofSeconds(30));

        var custom = bind(Map.of(
                "limely.payments.processor.base-url", "https://p.example/v1",
                "limely.payments.executor.max-tries", "3",
                "limely.payments.executor.backoff-cap", "5m",
                "limely.payments.executor.lease-duration", "90s"));
        assertThat(custom.executor().maxTries()).isEqualTo(3);
        assertThat(custom.executor().backoffCap()).isEqualTo(Duration.ofMinutes(5));
        assertThat(custom.executor().leaseDuration()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void backoffDoublesFromTheBaseUpToTheConfiguredCap() {
        var properties = bind(Map.of(
                "limely.payments.processor.base-url", "https://p.example/v1",
                "limely.payments.executor.backoff-base", "2s",
                "limely.payments.executor.backoff-cap", "20s"));
        PaymentResultService results = new PaymentResultService(null, null, null, null, properties, clock);

        assertThat(results.backoff(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(results.backoff(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(results.backoff(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(results.backoff(4)).isEqualTo(Duration.ofSeconds(16));
        assertThat(results.backoff(5)).as("capped").isEqualTo(Duration.ofSeconds(20));
        assertThat(results.backoff(50)).isEqualTo(Duration.ofSeconds(20));
    }

    private static PaymentProperties bind(Map<String, String> source) {
        return new Binder(new MapConfigurationPropertySource(source)).bind("limely.payments", PaymentProperties.class)
                .get();
    }
}
