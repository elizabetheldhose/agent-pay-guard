package io.github.elizabetheldhose.forensic.catalog;

import io.github.elizabetheldhose.forensic.catalog.entity.CategoryEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.ProductEntity;
import io.github.elizabetheldhose.forensic.catalog.entity.SellerEntity;
import io.github.elizabetheldhose.forensic.catalog.repository.CategoryRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.ProductRepository;
import io.github.elizabetheldhose.forensic.catalog.repository.SellerRepository;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "aws.opensearch.endpoint=https://localhost",
        "aws.s3.bucket-name=test-bucket",
        "spring.jpa.hibernate.ddl-auto=validate",
        "limely.auth.otp-secret=" + TestAuthConfig.OTP_SECRET,
        // Payments need a processor URL to start; this test never pays anything.
        "limely.payments.processor.base-url=http://localhost:9/unused",
        "limely.payments.executor.enabled=false"
})
@AutoConfigureMockMvc
// The app needs an OtpSender bean to start (fail closed); tests use the capturing fake.
@Import(TestAuthConfig.class)
// Fails (rather than skips) when Docker is unavailable, so a green build always means these ran.
@Testcontainers
class CatalogIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private SellerRepository sellerRepository;

    @BeforeEach
    void prepareCatalog() {
        productRepository.deleteAll();
        categoryRepository.deleteAll();
        sellerRepository.deleteAll();
        CategoryEntity fruits = categoryRepository.save(new CategoryEntity("fruits", "Fruits", 1));
        categoryRepository.save(new CategoryEntity("vegetables", "Vegetables", 2));
        SellerEntity seller = sellerRepository.save(new SellerEntity("Limely Fresh", true));
        productRepository.save(product("banana", "Banana", fruits, seller, 5000, 3, true));
        productRepository.save(product("apple", "Apple", fruits, seller, 12000, 9, true));
        productRepository.save(product("inactive-pear", "Pear", fruits, seller, 9000, 20, false));
        CategoryEntity vegetables = categoryRepository.findBySlug("vegetables").orElseThrow();
        productRepository.save(product("tomato", "Tomato", vegetables, seller, 3000, 7, true));
    }

    @Test
    void categoriesAreOrdered() throws Exception {
        mockMvc.perform(get("/api/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].slug").value("fruits"))
                .andExpect(jsonPath("$[1].slug").value("vegetables"));
    }

    @Test
    void filtersByCategoryAndHidesInactiveProducts() throws Exception {
        mockMvc.perform(get("/api/products").param("category", "fruits"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[*].categorySlug", everyItem(is("fruits"))))
                .andExpect(jsonPath("$.content[*].slug", not(hasItem("inactive-pear"))));
    }

    @Test
    void sortsByPriceInBothDirections() throws Exception {
        mockMvc.perform(get("/api/products").param("category", "fruits").param("sort", "price_asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].slug").value("banana"));
        mockMvc.perform(get("/api/products").param("category", "fruits").param("sort", "price_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].slug").value("apple"));
    }

    @Test
    void discountSortRanksByPercentOffThenSavingThenId() throws Exception {
        SellerEntity seller = sellerRepository.findAll().getFirst();
        CategoryEntity deals = categoryRepository.save(new CategoryEntity("deals", "Deals", 3));
        // Saved out of rank order on purpose. Percent off is (mrp - price) / mrp.
        productRepository.save(deal("forty-pct-small", 300, 500, 5, true, deals, seller));      // 40%, saves 200
        productRepository.save(deal("twenty-five-pct-big", 9000, 12000, 5, true, deals, seller)); // 25%, saves 3000
        productRepository.save(deal("forty-pct-large", 600, 1000, 5, true, deals, seller));     // 40%, saves 400
        productRepository.save(deal("forty-pct-mid-first", 450, 750, 5, true, deals, seller));  // 40%, saves 300
        productRepository.save(deal("fifty-pct-cheap", 100, 200, 5, true, deals, seller));      // 50%, saves 100
        productRepository.save(deal("forty-pct-mid-second", 450, 750, 5, true, deals, seller)); // same as above: id decides
        // None of these may appear.
        productRepository.save(deal("no-mrp", 100, null, 5, true, deals, seller));
        productRepository.save(deal("no-discount", 500, 500, 5, true, deals, seller));
        productRepository.save(deal("mrp-below-price", 500, 400, 5, true, deals, seller));
        productRepository.save(deal("sold-out", 100, 1000, 0, true, deals, seller));
        productRepository.save(deal("inactive", 100, 1000, 5, false, deals, seller));

        mockMvc.perform(get("/api/products").param("category", "deals").param("sort", "discount"))
                .andExpect(status().isOk())
                // A cheap item with a higher percent beats an expensive item with a bigger saving.
                .andExpect(jsonPath("$.content[*].slug", contains("fifty-pct-cheap", "forty-pct-large",
                        "forty-pct-mid-first", "forty-pct-mid-second", "forty-pct-small", "twenty-five-pct-big")))
                .andExpect(jsonPath("$.totalElements").value(6));

        // Stable paging: the second page continues exactly where the first stopped.
        mockMvc.perform(get("/api/products").param("category", "deals").param("sort", "DISCOUNT")
                        .param("size", "2").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].slug", contains("forty-pct-mid-first", "forty-pct-mid-second")))
                .andExpect(jsonPath("$.totalPages").value(3));
    }

    @Test
    void discountSortWithoutACategoryCoversTheWholeCatalogAndSkipsInactiveProducts() throws Exception {
        // From the shared fixtures (mrp = price + 1000): tomato 25%, banana 16.7%, apple 7.7%.
        mockMvc.perform(get("/api/products").param("sort", "discount"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].slug", contains("tomato", "banana", "apple")));
    }

    @Test
    void unknownSortIsRejectedAndTheMessageListsDiscount() throws Exception {
        mockMvc.perform(get("/api/products").param("sort", "cheapest"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("discount")));
    }

    @Test
    void appliesPagingAndRejectsOversizedPage() throws Exception {
        mockMvc.perform(get("/api/products").param("category", "fruits").param("size", "1").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1));
        mockMvc.perform(get("/api/products").param("size", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void unknownAndInactiveDetailAreProblemNotFound() throws Exception {
        mockMvc.perform(get("/api/products/missing"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Product not found"));
        mockMvc.perform(get("/api/products/inactive-pear"))
                .andExpect(status().isNotFound());
    }

    @Test
    void moneyIsIntegerPaiseAndDtoFieldsAreScoped() throws Exception {
        mockMvc.perform(get("/api/products/banana"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pricePaise").value(isA(Integer.class)))
                .andExpect(jsonPath("$.pricePaise").value(5000))
                .andExpect(jsonPath("$.seller.name").value("Limely Fresh"))
                .andExpect(jsonPath("$.seller.verified").value(true))
                .andExpect(jsonPath("$.active").doesNotExist());
        mockMvc.perform(get("/api/products").param("category", "fruits"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].description").doesNotExist());
    }

    private ProductEntity deal(String slug, int pricePaise, Integer mrpPaise, int stockQty, boolean active,
                               CategoryEntity category, SellerEntity seller) {
        return new ProductEntity(slug, slug, "Description", category, seller,
                "1 kg", pricePaise, mrpPaise, null, stockQty, new BigDecimal("4.5"), 1, active);
    }

    private ProductEntity product(String slug, String name, CategoryEntity category, SellerEntity seller,
                                  int pricePaise, int ratingCount, boolean active) {
        return new ProductEntity(slug, name, "Description", category, seller,
                "1 kg", pricePaise, pricePaise + 1000, null, 12, new BigDecimal("4.5"), ratingCount, active);
    }
}
