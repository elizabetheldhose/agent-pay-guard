package io.github.elizabetheldhose.forensic.cart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Shared PostgreSQL container for every cart test context. The container is started in a static
 * initializer, so a missing Docker daemon FAILS the suite instead of skipping it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "aws.opensearch.endpoint=https://localhost",
        "aws.s3.bucket-name=test-bucket",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc
abstract class CartTestSupport {
    static final String COOKIE = "limely_sid";
    private static final Pattern COOKIE_VALUE = Pattern.compile("limely_sid=([^;]*)");

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // Room for the parallel tests: 20+ requests waiting on one cart row each hold a connection.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "30");
    }

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper objectMapper;
    @LocalServerPort protected int port;

    protected final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private long categoryId;
    private long sellerId;

    @BeforeEach
    void resetDatabase() {
        jdbc.execute("TRUNCATE cart_item, cart, shopper_session, product, category, seller RESTART IDENTITY CASCADE");
        categoryId = jdbc.queryForObject(
                "INSERT INTO category (slug, name, sort_order) VALUES ('vegetables', 'Vegetables', 1) RETURNING id",
                Long.class);
        sellerId = jdbc.queryForObject(
                "INSERT INTO seller (name, verified) VALUES ('Limely Fresh', true) RETURNING id", Long.class);
    }

    protected long product(String slug, String name, int pricePaise, Integer mrpPaise, int stockQty, boolean active) {
        return jdbc.queryForObject("""
                        INSERT INTO product (slug, name, description, category_id, seller_id, unit_label,
                                             price_paise, mrp_paise, image_url, stock_qty, rating, rating_count, active)
                        VALUES (?, ?, 'Fresh', ?, ?, '500 g', ?, ?, NULL, ?, 4.5, 10, ?)
                        RETURNING id
                        """,
                Long.class, slug, name, categoryId, sellerId, pricePaise, mrpPaise, stockQty, active);
    }

    protected long sessionCount() {
        return jdbc.queryForObject("SELECT count(*) FROM shopper_session", Long.class);
    }

    // ---- MockMvc helpers ------------------------------------------------------------------

    protected static String addBody(String slug, Integer quantity) {
        return quantity == null
                ? "{\"productSlug\":\"" + slug + "\"}"
                : "{\"productSlug\":\"" + slug + "\",\"quantity\":" + quantity + "}";
    }

    protected static String setBody(int quantity, long expectedVersion) {
        return "{\"quantity\":" + quantity + ",\"expectedVersion\":" + expectedVersion + "}";
    }

    /** Adds one item with no cookie and returns the new session token from Set-Cookie. */
    protected String startSession(String slug) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON).content(addBody(slug, 1)))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return tokenFrom(result.getResponse().getHeader("Set-Cookie"));
    }

    protected static Cookie cookie(String token) {
        return new Cookie(COOKIE, token);
    }

    protected static String tokenFrom(String setCookieHeader) {
        assertThat(setCookieHeader).as("Set-Cookie header").isNotNull();
        Matcher matcher = COOKIE_VALUE.matcher(setCookieHeader);
        assertThat(matcher.find()).as("limely_sid in " + setCookieHeader).isTrue();
        return matcher.group(1);
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    // ---- Real HTTP helpers for the concurrency tests ---------------------------------------

    protected HttpResponse<String> httpPost(String token, String body) throws Exception {
        return http.send(request("/api/cart/items", token)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> httpPatch(String token, String slug, String body) throws Exception {
        return http.send(request("/api/cart/items/" + slug, token)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> httpGet(String token) throws Exception {
        return http.send(request("/api/cart", token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String token) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Cookie", COOKIE + "=" + token);
    }

    /** Runs all tasks at once (behind a start gate) and returns their results in order. */
    protected static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
