package io.github.elizabetheldhose.forensic.auth.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Phone OTP sign-in rules. Binding fails (and the app does not start) without a secret.
 *
 * @param otpSecret        server secret (32+ characters) keying the code hash and Redis key names
 * @param codeTtl          how long a code is valid
 * @param maxAttempts      wrong codes allowed per code before the phone is locked
 * @param lockDuration     how long a phone stays locked after too many wrong codes
 * @param resendCooldown   minimum gap between two sends to one phone
 * @param sendWindow       window for the per-phone and per-IP send limits
 * @param maxSendsPerPhone codes sent to one phone per window
 * @param ipHourlyLimit    code requests from one client IP per {@code sendWindow} (1 hour by default),
 *                         counted even when refused; {@code limely.auth.ip-hourly-limit}, default 20
 */
@Validated
@ConfigurationProperties("limely.auth")
public record AuthProperties(
        @NotNull(message = "limely.auth.otp-secret (LIMELY_OTP_SECRET) must be set")
        @Size(min = 32, message = "limely.auth.otp-secret (LIMELY_OTP_SECRET) must be at least 32 characters")
        String otpSecret,
        @NotNull Duration codeTtl,
        @Min(1) int maxAttempts,
        @NotNull Duration lockDuration,
        @NotNull Duration resendCooldown,
        @NotNull Duration sendWindow,
        @Min(1) int maxSendsPerPhone,
        @DefaultValue("20") @Min(1) int ipHourlyLimit
) {
    @Override
    public String toString() {
        // Never print the secret (Boot can log bound properties on failure).
        return "AuthProperties[codeTtl=" + codeTtl + ", maxAttempts=" + maxAttempts + ", lockDuration="
                + lockDuration + ", resendCooldown=" + resendCooldown + ", sendWindow=" + sendWindow
                + ", maxSendsPerPhone=" + maxSendsPerPhone + ", ipHourlyLimit=" + ipHourlyLimit + "]";
    }
}
