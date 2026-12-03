package io.github.elizabetheldhose.forensic.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.trust.payment.ProcessorCircuitBreaker;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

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
 * Shared full-application context for cart and auth tests, on the shared PostgreSQL and Redis
 * containers ({@link TestContainers}). Every test starts with empty shop tables and empty Redis.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "aws.opensearch.endpoint=https://localhost",
        "aws.s3.bucket-name=test-bucket",
        "spring.jpa.hibernate.ddl-auto=validate",
        "limely.auth.otp-secret=" + TestAuthConfig.OTP_SECRET,
        // Tests call TrustHousekeeping directly; no background run may race them.
        "limely.trust.housekeeping.enabled=false",
        // Same for the payment executor: tests call pollOnce() themselves.
        "limely.payments.executor.enabled=false",
        // The executor talks to the built-in fake processor over real HTTP, on this application's own port.
        "limely.payments.processor.base-url=http://localhost:${local.server.port}/fake-processor",
        // Short client timeout so the timeout faults stay fast; the fake stalls longer than that.
        "limely.payments.processor.read-timeout=1s",
        "limely.fake-processor.stall=2500ms",
        "limely.fake-processor.slow=300ms",
        // Fault injection is off unless opted in (FaultGuard); the fault-mode tests need it.
        "limely.fake-processor.faults.enabled=true",
        // Limely Assistant: on, with a fixed test key; the reconciler is driven by the tests, and the assistant
        // reaches the gate over real HTTP on this application's own port, like any agent.
        "limely.assistant.enabled=true",
        "limely.assistant.agent-key-encryption-key=" + IntegrationTestSupport.AGENT_KEY_B64,
        "limely.assistant.reconciler-enabled=false",
        "limely.assistant.gate-base-url=http://localhost:${local.server.port}"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(TestAuthConfig.class)
public abstract class IntegrationTestSupport {
    public static final String COOKIE = "limely_sid";
    /** Base64 of 32 bytes: the test key that encrypts managed agent private keys. */
    public static final String AGENT_KEY_B64 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    public static final String ORIGIN = TestAuthConfig.ALLOWED_ORIGIN;
    private static final Pattern COOKIE_VALUE = Pattern.compile("limely_sid=([^;]*)");

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestContainers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", TestContainers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", TestContainers.POSTGRES::getPassword);
        // Room for the parallel tests: 20+ requests waiting on one cart row each hold a connection.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "30");
        registry.add("spring.data.redis.host", TestContainers.REDIS::getHost);
        registry.add("spring.data.redis.port", () -> TestContainers.REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
    }

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper objectMapper;
    @Autowired protected StringRedisTemplate redis;
    @Autowired protected CapturingOtpSender otpSender;
    @Autowired protected MutableClock clock;
    @Autowired protected MutableLlmLimits limits;
    @Autowired protected MutableManualResolveSwitch manualResolve;
    @Autowired protected TestCrashHook crashHook;
    @Autowired protected ProcessorCircuitBreaker circuitBreaker;
    @LocalServerPort protected int port;

    protected final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private long categoryId;
    private long sellerId;

    /** The reset wipes every table, so it only ever runs against the throwaway test container. */
    static void requireThrowawayDatabase(String url) {
        if (url == null || !url.equals(TestContainers.POSTGRES.getJdbcUrl())) {
            throw new IllegalStateException("Refusing to reset a database that is not the test container: " + url);
        }
    }

    @BeforeEach
    protected void resetState() {
        requireThrowawayDatabase(jdbc.execute(
                (java.sql.Connection connection) -> connection.getMetaData().getURL()));
        clock.reset();
        limits.reset();
        manualResolve.reset();
        crashHook.reset();
        circuitBreaker.reset();
        // ledger_entry refuses TRUNCATE; the reset (and only the reset) lifts that for one statement.
        jdbc.execute("ALTER TABLE ledger_entry DISABLE TRIGGER ledger_entry_no_truncate");
        try {
            jdbc.execute("TRUNCATE ledger_entry, ledger_head, used_nonce, payment_outbox, payment_attempt, cart_snapshot_line, "
                    + "cart_snapshot, mandate_period, mandate, agent_key, "
                    + "cart_item, cart, shopper_session, user_address, app_user, product, category, seller "
                    + "RESTART IDENTITY CASCADE");
        } finally {
            jdbc.execute("ALTER TABLE ledger_entry ENABLE TRIGGER ledger_entry_no_truncate");
        }
        jdbc.execute("TRUNCATE fake_processor.charge");
        jdbc.execute("UPDATE fake_processor.fault SET mode = 'NONE', sticky = FALSE");
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        otpSender.reset();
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

    // ---- Cart helpers (MockMvc) -----------------------------------------------------------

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
        return startSession(slug, 1);
    }

    protected String startSession(String slug, int quantity) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON).content(addBody(slug, quantity)))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return tokenFrom(result.getResponse().getHeader("Set-Cookie"));
    }

    /** Adds to the cart of an existing session (guest or signed in). */
    protected JsonNode addItem(String token, String slug, int quantity) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody(slug, quantity)))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json(result);
    }

    protected JsonNode getCart(String token) throws Exception {
        MockHttpServletRequestBuilder request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/cart");
        if (token != null) {
            request.cookie(cookie(token));
        }
        return json(mockMvc.perform(request).andReturn());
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

    // ---- Auth helpers (MockMvc) -----------------------------------------------------------

    protected static String phoneBody(String phone) {
        return "{\"phone\":\"" + phone + "\"}";
    }

    protected static String verifyBody(String phone, String code) {
        return "{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}";
    }

    protected MvcResult requestOtp(String phone) throws Exception {
        return mockMvc.perform(post("/api/auth/otp/request")
                .contentType(MediaType.APPLICATION_JSON).content(phoneBody(phone))).andReturn();
    }

    protected MvcResult verifyOtp(String phone, String code, String token) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/auth/otp/verify")
                .contentType(MediaType.APPLICATION_JSON).content(verifyBody(phone, code));
        if (token != null) {
            request.cookie(cookie(token));
        }
        return mockMvc.perform(request).andReturn();
    }

    /** Requests and verifies a code; returns the verify result (expects 200). */
    protected MvcResult signIn(String phone, String token) throws Exception {
        assertThat(requestOtp(phone).getResponse().getStatus()).isEqualTo(202);
        // Clear the resend cooldown so a test can sign the same phone in again straight away.
        redis.delete(redis.keys("otp:cooldown:*"));
        String code = otpSender.lastCode(phone).orElseThrow();
        MvcResult result = verifyOtp(phone, code, token);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return result;
    }

    /** Signs in and returns the new session token. */
    protected String signInToken(String phone, String token) throws Exception {
        return tokenFrom(signIn(phone, token).getResponse().getHeader("Set-Cookie"));
    }

    // ---- Real HTTP helpers ----------------------------------------------------------------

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

    /** A JSON request with the allowed Origin and, when {@code token} is non-null, the session cookie. */
    protected HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Origin", ORIGIN);
        if (token != null) {
            builder.header("Cookie", COOKIE + "=" + token);
        }
        return builder;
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
