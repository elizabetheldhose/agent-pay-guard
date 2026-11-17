package io.github.elizabetheldhose.forensic.catalog.controller;

import io.github.elizabetheldhose.forensic.catalog.dto.CategoryDto;
import io.github.elizabetheldhose.forensic.catalog.dto.ProductDetailDto;
import io.github.elizabetheldhose.forensic.catalog.dto.ProductPageDto;
import io.github.elizabetheldhose.forensic.catalog.service.CatalogService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
@Validated
public class CatalogController {
    private final CatalogService catalogService;

    public CatalogController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/categories")
    public List<CategoryDto> categories() {
        return catalogService.getCategories();
    }

    @GetMapping("/products")
    public ProductPageDto products(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "popular") String sort,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return catalogService.getProducts(category, q, sort, page, size);
    }

    @GetMapping("/products/{slug}")
    public ProductDetailDto product(@PathVariable String slug) {
        return catalogService.getProduct(slug);
    }
}
