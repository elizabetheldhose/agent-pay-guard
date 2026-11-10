package io.github.elizabetheldhose.forensic.catalog.service;

import io.github.elizabetheldhose.forensic.catalog.dto.CategoryDto;
import io.github.elizabetheldhose.forensic.catalog.dto.ProductDetailDto;
import io.github.elizabetheldhose.forensic.catalog.dto.ProductListDto;
import io.github.elizabetheldhose.forensic.catalog.dto.ProductPageDto;
import io.github.elizabetheldhose.forensic.catalog.entity.CategoryEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import io.github.elizabetheldhose.forensic.catalog.exception.InvalidCatalogQueryException;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import io.github.elizabetheldhose.forensic.catalog.repository.CategoryRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.ProductRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
@Transactional(readOnly = true)
public class CatalogService {
    private static final int MAX_PAGE_SIZE = 50;

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;

    public CatalogService(CategoryRepository categoryRepository, ProductRepository productRepository) {
        this.categoryRepository = categoryRepository;
        this.productRepository = productRepository;
    }

    public List<CategoryDto> getCategories() {
        return categoryRepository.findAllByOrderBySortOrderAsc().stream()
                .map(category -> new CategoryDto(
                        category.getId(), category.getSlug(), category.getName(), category.getSortOrder()))
                .toList();
    }

    public ProductPageDto getProducts(String category, String sort, int page, int size) {
        if (page < 0) {
            throw new InvalidCatalogQueryException("page must be zero or greater.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidCatalogQueryException("size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (category != null && category.isBlank()) {
            throw new InvalidCatalogQueryException("category must not be blank.");
        }

        Sort ordering = parseSort(sort);
        Pageable pageable = PageRequest.of(page, size, ordering);
        Page<ProductEntity> result = category == null
                ? productRepository.findAllByActiveTrue(pageable)
                : productRepository.findAllByActiveTrueAndCategory_Slug(category, pageable);

        List<ProductListDto> items = result.getContent().stream().map(this::toListDto).toList();
        return new ProductPageDto(items, result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages(), result.isFirst(), result.isLast());
    }

    public ProductDetailDto getProduct(String slug) {
        ProductEntity product = productRepository.findBySlugAndActiveTrue(slug)
                .orElseThrow(() -> new ProductNotFoundException(slug));
        return toDetailDto(product);
    }

    private Sort parseSort(String sort) {
        if (sort == null) {
            throw new InvalidCatalogQueryException("sort must be one of popular, price_asc, or price_desc.");
        }
        return switch (sort.toLowerCase(Locale.ROOT)) {
            case "popular" -> Sort.by(Sort.Order.desc("ratingCount"), Sort.Order.desc("rating"),
                    Sort.Order.asc("name"), Sort.Order.asc("id"));
            case "price_asc" -> Sort.by(Sort.Order.asc("pricePaise"), Sort.Order.asc("id"));
            case "price_desc" -> Sort.by(Sort.Order.desc("pricePaise"), Sort.Order.asc("id"));
            default -> throw new InvalidCatalogQueryException(
                    "sort must be one of popular, price_asc, or price_desc.");
        };
    }

    private ProductListDto toListDto(ProductEntity product) {
        CategoryEntity category = product.getCategory();
        return new ProductListDto(product.getId(), product.getSlug(), product.getName(),
                category.getSlug(), category.getName(), product.getUnitLabel(), product.getPricePaise(),
                product.getMrpPaise(), product.getImageUrl(), product.getStockQty(), product.getRating(),
                product.getRatingCount());
    }

    private ProductDetailDto toDetailDto(ProductEntity product) {
        CategoryEntity category = product.getCategory();
        return new ProductDetailDto(product.getId(), product.getSlug(), product.getName(),
                product.getDescription(), product.getUnitLabel(), product.getPricePaise(),
                product.getMrpPaise(), product.getImageUrl(), product.getStockQty(), product.getRating(),
                product.getRatingCount(),
                new ProductDetailDto.CategorySummary(category.getSlug(), category.getName()),
                new ProductDetailDto.SellerSummary(product.getSeller().getName(), product.getSeller().isVerified()));
    }
}
