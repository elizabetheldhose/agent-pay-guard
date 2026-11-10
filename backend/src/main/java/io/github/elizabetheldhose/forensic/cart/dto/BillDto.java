package io.github.elizabetheldhose.forensic.cart.dto;

/** Server-computed bill. All values are integer paise. */
public record BillDto(
        long itemTotalPaise,
        long mrpTotalPaise,
        long deliveryFeePaise,
        boolean freeDelivery,
        long freeDeliveryShortfallPaise,
        long handlingFeePaise,
        long toPayPaise,
        long savingsPaise
) {
}
