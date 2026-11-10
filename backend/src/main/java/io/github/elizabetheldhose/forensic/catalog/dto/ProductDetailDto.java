package io.github.elizabetheldhose.forensic.catalog.dto;

import java.math.BigDecimal;

public record ProductDetailDto(
        Long id,
        String slug,
        String name,
        String description,
        String unitLabel,
        int pricePaise,
        Integer mrpPaise,
        String imageUrl,
        int stockQty,
        BigDecimal rating,
        int ratingCount,
        CategorySummary category,
        SellerSummary seller
) {
    public record CategorySummary(String slug, String name) {}
    public record SellerSummary(String name, boolean verified) {}
}
