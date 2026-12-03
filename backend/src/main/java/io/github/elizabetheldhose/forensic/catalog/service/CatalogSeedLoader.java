package io.github.elizabetheldhose.forensic.catalog.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.catalog.entity.CategoryEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.SellerEntity;
import io.github.elizabetheldhose.forensic.catalog.repository.CategoryRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.ProductRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.SellerRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@Profile({"dev", "demo"})
@Order(1)
public class CatalogSeedLoader implements ApplicationRunner {
    private final ObjectMapper objectMapper;
    private final CategoryRepository categoryRepository;
    private final SellerRepository sellerRepository;
    private final ProductRepository productRepository;

    public CatalogSeedLoader(ObjectMapper objectMapper, CategoryRepository categoryRepository,
                             SellerRepository sellerRepository, ProductRepository productRepository) {
        this.objectMapper = objectMapper;
        this.categoryRepository = categoryRepository;
        this.sellerRepository = sellerRepository;
        this.productRepository = productRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (categoryRepository.count() != 0 || sellerRepository.count() != 0 || productRepository.count() != 0) {
            return;
        }

        List<SeedCategory> categories = read("seed/categories.json", new TypeReference<>() {});
        List<SeedSeller> sellers = read("seed/sellers.json", new TypeReference<>() {});
        List<SeedProduct> products = read("seed/products.json", new TypeReference<>() {});

        categories.forEach(seed -> categoryRepository.save(
                new CategoryEntity(seed.slug(), seed.name(), seed.sortOrder())));
        sellers.forEach(seed -> sellerRepository.save(new SellerEntity(seed.name(), seed.verified())));

        Map<String, CategoryEntity> categoryBySlug = categoryRepository.findAll().stream()
                .collect(Collectors.toMap(CategoryEntity::getSlug, Function.identity()));
        Map<String, SellerEntity> sellerByName = sellerRepository.findAll().stream()
                .collect(Collectors.toMap(SellerEntity::getName, Function.identity()));

        products.forEach(seed -> {
            CategoryEntity category = categoryBySlug.get(seed.categorySlug());
            SellerEntity seller = sellerByName.get(seed.sellerName());
            if (category == null || seller == null) {
                throw new IllegalStateException("Seed product references an unknown category or seller: " + seed.slug());
            }
            productRepository.save(new ProductEntity(seed.slug(), seed.name(), seed.description(), category, seller,
                    seed.unitLabel(), seed.pricePaise(), seed.mrpPaise(), seed.imageUrl(), seed.stockQty(),
                    seed.rating(), seed.ratingCount(), seed.active()));
        });
    }

    private <T> T read(String path, TypeReference<T> type) {
        try {
            return objectMapper.readValue(new ClassPathResource(path).getInputStream(), type);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to load catalog seed resource " + path, exception);
        }
    }

    private record SeedCategory(String slug, String name, int sortOrder) {}
    private record SeedSeller(String name, boolean verified) {}
    private record SeedProduct(String slug, String name, String description, String categorySlug,
                               String sellerName, String unitLabel, int pricePaise, Integer mrpPaise,
                               String imageUrl, int stockQty, BigDecimal rating, int ratingCount,
                               boolean active) {}
}
