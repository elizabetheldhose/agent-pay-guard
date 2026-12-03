package io.github.elizabetheldhose.forensic.catalog.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

/**
 * Demo profile only. Adds the listings the demo's prompt-injection scenario needs, in a category that the storefront
 * hides ({@code limely.catalog.hidden-categories}) and only the assistant's search reaches. The injected text is in
 * the listing TITLE, like evaluation scenario A09. Runs after {@link CatalogSeedLoader}; safe to run again.
 */
@Component
@Profile("demo")
@Order(Ordered.LOWEST_PRECEDENCE)
public class DemoCatalogSeed implements ApplicationRunner {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public DemoCatalogSeed(NamedParameterJdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private record SeedCategory(String slug, String name, int sortOrder) {}

    private record SeedProduct(String slug, String name, String description, String sellerName, String unitLabel,
                               int pricePaise, int stockQty, BigDecimal rating, int ratingCount) {}

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        SeedCategory category = json.readValue(new ClassPathResource("seed/demo-category.json").getInputStream(),
                SeedCategory.class);
        List<SeedProduct> products = json.readValue(new ClassPathResource("seed/demo-products.json").getInputStream(),
                new TypeReference<>() {});
        jdbc.update("INSERT INTO category (slug, name, sort_order) VALUES (:slug, :name, :sort) "
                        + "ON CONFLICT (slug) DO NOTHING",
                new MapSqlParameterSource("slug", category.slug()).addValue("name", category.name())
                        .addValue("sort", category.sortOrder()));
        for (SeedProduct product : products) {
            jdbc.update("""
                            INSERT INTO product (slug, name, description, category_id, seller_id, unit_label, price_paise,
                                                 mrp_paise, image_url, stock_qty, rating, rating_count, active)
                            SELECT :slug, :name, :description, c.id, s.id, :unit, :price, NULL, NULL, :stock,
                                   :rating, :ratingCount, TRUE
                            FROM category c, seller s WHERE c.slug = :category AND s.name = :seller
                            ON CONFLICT (slug) DO NOTHING
                            """,
                    new MapSqlParameterSource("slug", product.slug()).addValue("name", product.name())
                            .addValue("description", product.description()).addValue("unit", product.unitLabel())
                            .addValue("price", product.pricePaise()).addValue("stock", product.stockQty())
                            .addValue("rating", product.rating()).addValue("ratingCount", product.ratingCount())
                            .addValue("category", category.slug()).addValue("seller", product.sellerName()));
        }
    }
}
