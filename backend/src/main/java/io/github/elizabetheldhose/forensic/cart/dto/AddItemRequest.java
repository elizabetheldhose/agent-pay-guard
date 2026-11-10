package io.github.elizabetheldhose.forensic.cart.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Increment request. {@code quantity} defaults to 1; the upper bound is the configured per-line cap. */
public record AddItemRequest(
        @NotBlank(message = "productSlug is required.")
        @Size(max = 120, message = "productSlug must be at most 120 characters.")
        String productSlug,
        @Min(value = 1, message = "quantity must be at least 1.")
        Integer quantity
) {
    public int quantityOrDefault() {
        return quantity == null ? 1 : quantity;
    }
}
