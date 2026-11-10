package io.github.elizabetheldhose.forensic.cart.dto;

/**
 * One cart line, priced at the CURRENT catalog price.
 *
 * @param priceAtAddPaise display only: what the shopper saw when the line was created
 * @param priceChanged    {@code unitPricePaise != priceAtAddPaise}
 * @param maxQuantity     the most this line can hold right now: min(stock, per-line cap)
 * @param available       false when the product is inactive or out of stock; such lines are
 *                        excluded from the bill and the item count
 */
public record CartLineDto(
        String slug,
        String name,
        String unitLabel,
        String imageUrl,
        int quantity,
        int unitPricePaise,
        int priceAtAddPaise,
        boolean priceChanged,
        long lineTotalPaise,
        Integer mrpPaise,
        int maxQuantity,
        boolean available
) {
}
