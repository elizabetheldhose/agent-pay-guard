package io.github.elizabetheldhose.forensic.catalog.service;

import io.github.elizabetheldhose.forensic.catalog.entity.CategoryEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import io.github.elizabetheldhose.forensic.catalog.repository.CategoryRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogServiceTest {
    @Mock private CategoryRepository categoryRepository;
    @Mock private ProductRepository productRepository;
    private CatalogService service;

    @BeforeEach
    void setUp() {
        service = new CatalogService(categoryRepository, productRepository);
    }

    @Test
    void appliesCategoryFilterAndRequestedPage() {
        CategoryEntity category = new CategoryEntity("fruits", "Fruits", 1);
        ProductEntity product = new ProductEntity("apple", "Apple", "Crisp", category, null,
                "1 kg", 19900, 22000, null, 4, new BigDecimal("4.5"), 22, true);
        when(productRepository.findAllByActiveTrueAndCategory_Slug(eq("fruits"), any()))
                .thenAnswer(call -> {
                    var pageable = call.getArgument(1, org.springframework.data.domain.Pageable.class);
                    return new PageImpl<>(List.of(product), pageable, 1);
                });

        var result = service.getProducts("fruits", "popular", 2, 8);

        assertEquals(2, result.page());
        assertEquals(8, result.size());
        assertEquals("apple", result.content().getFirst().slug());
        assertEquals(19900, result.content().getFirst().pricePaise());
        verify(productRepository).findAllByActiveTrueAndCategory_Slug(eq("fruits"), any());
    }

    @Test
    void popularSortUsesCountThenRatingAndStableTieBreakers() {
        when(productRepository.findAllByActiveTrue(any())).thenAnswer(call -> {
            var pageable = call.getArgument(0, org.springframework.data.domain.Pageable.class);
            return new PageImpl<>(List.of(), pageable, 0);
        });

        service.getProducts(null, "popular", 0, 20);

        var captor = org.mockito.ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        verify(productRepository).findAllByActiveTrue(captor.capture());
        assertEquals(PageRequest.of(0, 20, captor.getValue().getSort()), captor.getValue());
        assertEquals(List.of("ratingCount: DESC", "rating: DESC", "name: ASC", "id: ASC"),
                captor.getValue().getSort().stream().map(order -> order.getProperty() + ": " + order.getDirection()).toList());
    }

    @Test
    void discountSortUsesTheDiscountQueryWithAnUnsortedPageable() {
        when(productRepository.findDiscounted(any())).thenAnswer(call -> {
            var pageable = call.getArgument(0, org.springframework.data.domain.Pageable.class);
            return new PageImpl<>(List.of(), pageable, 0);
        });

        service.getProducts(null, "Discount", 1, 8);

        var captor = org.mockito.ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        verify(productRepository).findDiscounted(captor.capture());
        // The ranking lives in the query, so the Pageable carries no sort of its own.
        assertEquals(PageRequest.of(1, 8), captor.getValue());
        assertTrue(captor.getValue().getSort().isUnsorted());
        verify(productRepository, never()).findAllByActiveTrue(any());
    }

    @Test
    void discountSortWithACategoryUsesTheCategoryQuery() {
        when(productRepository.findDiscountedInCategory(eq("fruits"), any())).thenAnswer(call -> {
            var pageable = call.getArgument(1, org.springframework.data.domain.Pageable.class);
            return new PageImpl<>(List.of(), pageable, 0);
        });

        service.getProducts("fruits", "discount", 0, 20);

        verify(productRepository).findDiscountedInCategory(eq("fruits"), any());
    }

    @Test
    void rejectsUnknownAndMissingSort() {
        assertThrows(RuntimeException.class, () -> service.getProducts(null, "cheapest", 0, 20));
        assertThrows(RuntimeException.class, () -> service.getProducts(null, null, 0, 20));
    }

    @Test
    void rejectsPageSizesAboveMaximum() {
        assertThrows(RuntimeException.class, () -> service.getProducts(null, "popular", 0, 51));
    }
}
