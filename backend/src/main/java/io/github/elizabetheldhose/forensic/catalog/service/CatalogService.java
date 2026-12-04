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
import io.github.elizabetheldhose.forensic.catalog.repository.ProductSearchRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class CatalogService {
    private static final int MAX_PAGE_SIZE = 50;
    static final int MIN_QUERY_LENGTH = 2;
    static final int MAX_QUERY_LENGTH = 64;
    private static final String SORT_MESSAGE = "sort must be one of popular, price_asc, price_desc, or discount.";

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final ProductSearchRepository searchRepository;
    /** Categories the storefront never shows (limely.catalog.hidden-categories); the assistant still reaches them. */
    private final Set<String> hiddenCategories;

    public CatalogService(CategoryRepository categoryRepository, ProductRepository productRepository,
                          ProductSearchRepository searchRepository) {
        this(categoryRepository, productRepository, searchRepository, List.of());
    }

    @Autowired
    public CatalogService(CategoryRepository categoryRepository, ProductRepository productRepository,
                          ProductSearchRepository searchRepository,
                          @Value("${limely.catalog.hidden-categories:}") List<String> hiddenCategories) {
        this.categoryRepository = categoryRepository;
        this.productRepository = productRepository;
        this.searchRepository = searchRepository;
        this.hiddenCategories = hiddenCategories == null ? Set.of() : hiddenCategories.stream()
                .map(String::strip).filter(slug -> !slug.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public List<CategoryDto> getCategories() {
        return categoryRepository.findAllByOrderBySortOrderAsc().stream()
                .filter(category -> !hiddenCategories.contains(category.getSlug()))
                .map(category -> new CategoryDto(
                        category.getId(), category.getSlug(), category.getName(), category.getSortOrder()))
                .toList();
    }

    /**
     * @param q optional search text. When present the results are ranked by relevance and {@code sort} is
     *          validated but otherwise ignored.
     */
    public ProductPageDto getProducts(String category, String q, String sort, int page, int size) {
        if (page < 0) {
            throw new InvalidCatalogQueryException("page must be zero or greater.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidCatalogQueryException("size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (category != null && category.isBlank()) {
            throw new InvalidCatalogQueryException("category must not be blank.");
        }
        if (q == null && category != null && hiddenCategories.contains(category)) {
            return new ProductPageDto(List.of(), page, size, 0, 0, page == 0, true);
        }

        if (q != null) {
            String query = validateSearchText(q);
            if (!isDiscountSort(sort)) {
                parseSort(sort); // still validated, so a typo in sort is not silently accepted
            }
            var found = hiddenCategories.isEmpty() ? searchRepository.search(query, category, page, size)
                    : searchRepository.search(query, category, page, size, hiddenCategories);
            int totalPages = (int) ((found.total() + size - 1) / size);
            return new ProductPageDto(found.items(), page, size, found.total(), totalPages, page == 0,
                    page + 1 >= totalPages);
        }

        Page<ProductEntity> result;
        if (isDiscountSort(sort)) {
            // Ordering (percent off, saving, id) is fixed inside the query, so the Pageable is unsorted.
            Pageable pageable = PageRequest.of(page, size);
            result = category == null
                    ? (hiddenCategories.isEmpty() ? productRepository.findDiscounted(pageable)
                            : productRepository.findDiscountedExcluding(hiddenCategories, pageable))
                    : productRepository.findDiscountedInCategory(category, pageable);
        } else {
            Pageable pageable = PageRequest.of(page, size, parseSort(sort));
            result = category == null
                    ? (hiddenCategories.isEmpty() ? productRepository.findAllByActiveTrue(pageable)
                            : productRepository.findAllByActiveTrueAndCategory_SlugNotIn(hiddenCategories, pageable))
                    : productRepository.findAllByActiveTrueAndCategory_Slug(category, pageable);
        }

        List<ProductListDto> items = result.getContent().stream().map(this::toListDto).toList();
        return new ProductPageDto(items, result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages(), result.isFirst(), result.isLast());
    }

    public ProductDetailDto getProduct(String slug) {
        ProductEntity product = productRepository.findBySlugAndActiveTrue(slug)
                .orElseThrow(() -> new ProductNotFoundException(slug));
        if (hiddenCategories.contains(product.getCategory().getSlug())) {
            throw new ProductNotFoundException(slug);
        }
        return toDetailDto(product);
    }

    private static String validateSearchText(String q) {
        String query = q.strip();
        if (query.length() < MIN_QUERY_LENGTH || query.length() > MAX_QUERY_LENGTH) {
            throw new InvalidCatalogQueryException(
                    "q must be between " + MIN_QUERY_LENGTH + " and " + MAX_QUERY_LENGTH + " characters.");
        }
        if (query.chars().anyMatch(Character::isISOControl)) {
            throw new InvalidCatalogQueryException("q must not contain control characters.");
        }
        return query;
    }

    private static boolean isDiscountSort(String sort) {
        return sort != null && "discount".equals(sort.toLowerCase(Locale.ROOT));
    }

    private Sort parseSort(String sort) {
        if (sort == null) {
            throw new InvalidCatalogQueryException(SORT_MESSAGE);
        }
        return switch (sort.toLowerCase(Locale.ROOT)) {
            case "popular" -> Sort.by(Sort.Order.desc("ratingCount"), Sort.Order.desc("rating"),
                    Sort.Order.asc("name"), Sort.Order.asc("id"));
            case "price_asc" -> Sort.by(Sort.Order.asc("pricePaise"), Sort.Order.asc("id"));
            case "price_desc" -> Sort.by(Sort.Order.desc("pricePaise"), Sort.Order.asc("id"));
            default -> throw new InvalidCatalogQueryException(SORT_MESSAGE);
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
