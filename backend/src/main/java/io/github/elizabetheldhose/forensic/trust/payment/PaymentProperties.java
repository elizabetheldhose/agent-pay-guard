package io.github.elizabetheldhose.forensic.trust.payment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Payment execution settings. Binding fails (and the application does not start) without
 * {@code limely.payments.processor.base-url}: there is no default processor, so a deployment can
 * never silently pay through the wrong one (or through none).
 *
 * @param processor the external payment processor the executor calls over HTTP
 * @param executor  how the outbox poller claims, retries and gives up
 */
@Validated
@ConfigurationProperties("limely.payments")
public record PaymentProperties(
        @Valid @NotNull @DefaultValue Processor processor,
        @Valid @NotNull @DefaultValue Executor executor,
        @Valid @NotNull @DefaultValue ManualResolve manualResolve
) {
    /**
     * @param enabled exposes {@code POST /api/trust/payments/{id}/resolve}, which lets the signed-in user settle
     *                their own MANUAL_REVIEW payment. OFF unless set; the dev profile turns it on. Resolving to
     *                SUCCEEDED is a claim that the money moved: in a real system only an operator may make it.
     */
    public record ManualResolve(@DefaultValue("false") boolean enabled) {}

    /**
     * @param baseUrl        e.g. {@code https://processor.example/v1}; may contain {@code ${...}}
     *                       placeholders that are resolved at call time (tests use {@code local.server.port})
     * @param connectTimeout TCP connect timeout
     * @param readTimeout    whole-request timeout; a charge slower than this is UNKNOWN, never FAILED
     */
    public record Processor(
            @NotBlank(message = "limely.payments.processor.base-url (LIMELY_PAYMENTS_PROCESSOR_BASE_URL) must be set")
            String baseUrl,
            @DefaultValue("2s") @NotNull Duration connectTimeout,
            @DefaultValue("5s") @NotNull Duration readTimeout
    ) {}

    /**
     * @param enabled          runs the scheduled poller (tests switch it off and call pollOnce directly)
     * @param pollInterval     pause between polls
     * @param batchSize        most payments one poll claims and runs
     * @param leaseDuration    how long a claimed payment belongs to its executor; an executor that
     *                         dies is recovered when this has passed
     * @param maxTries         unresolved rounds before MANUAL_REVIEW
     * @param backoffBase      delay before the first status query; doubles with every unresolved round
     * @param backoffCap       longest delay between two rounds
     * @param breakerThreshold consecutive timeouts/5xx that open the circuit breaker
     * @param breakerOpenFor   how long new charges are paused (status queries continue)
     */
    public record Executor(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("500ms") @NotNull Duration pollInterval,
            @DefaultValue("10") @Min(1) int batchSize,
            @DefaultValue("30s") @NotNull Duration leaseDuration,
            @DefaultValue("8") @Min(1) int maxTries,
            @DefaultValue("1s") @NotNull Duration backoffBase,
            @DefaultValue("60s") @NotNull Duration backoffCap,
            @DefaultValue("5") @Min(1) int breakerThreshold,
            @DefaultValue("30s") @NotNull Duration breakerOpenFor
    ) {}
}
