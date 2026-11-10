package io.github.elizabetheldhose.forensic.cart.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Anonymous shopper session cookie settings.
 *
 * @param cookieName   cookie that carries the raw session token
 * @param ttl          lifetime of a session from creation (fixed, not sliding)
 * @param cookieSecure adds the {@code Secure} attribute; disabled only in the dev profile
 */
@Validated
@ConfigurationProperties("limely.session")
public record SessionProperties(
        @NotBlank String cookieName,
        @NotNull Duration ttl,
        boolean cookieSecure
) {
}
