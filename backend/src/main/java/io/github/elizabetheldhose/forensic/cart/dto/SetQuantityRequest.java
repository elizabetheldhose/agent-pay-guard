package io.github.elizabetheldhose.forensic.cart.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Set-quantity request; {@code quantity} 0 removes the line. */
public record SetQuantityRequest(
        @NotNull(message = "quantity is required.")
        @Min(value = 0, message = "quantity must be zero or greater.")
        Integer quantity,
        @NotNull(message = "expectedVersion is required.")
        @Min(value = 0, message = "expectedVersion must be zero or greater.")
        Long expectedVersion
) {
}
