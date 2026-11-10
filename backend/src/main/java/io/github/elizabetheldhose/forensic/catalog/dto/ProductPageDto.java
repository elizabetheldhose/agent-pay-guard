package io.github.elizabetheldhose.forensic.catalog.dto;

import java.util.List;

public record ProductPageDto(
        List<ProductListDto> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}
