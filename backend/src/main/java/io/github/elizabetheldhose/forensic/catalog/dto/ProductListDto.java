package io.github.elizabetheldhose.forensic.catalog.dto;

import java.math.BigDecimal;

public record ProductListDto(
        Long id,
        String slug,
        String name,
        String categorySlug,
        String categoryName,
        String unitLabel,
        int pricePaise,
        Integer mrpPaise,
        String imageUrl,
        int stockQty,
        BigDecimal rating,
        int ratingCount
) {
}
