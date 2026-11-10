package io.github.elizabetheldhose.forensic.cart.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Cart rules and bill inputs. All money values are integer paise.
 */
@Validated
@ConfigurationProperties("limely.cart")
public record CartProperties(
        @Min(1) int maxQuantityPerLine,
        @Min(0) int deliveryFeePaise,
        @Min(0) int freeDeliveryThresholdPaise,
        @Min(0) int handlingFeePaise
) {
}
