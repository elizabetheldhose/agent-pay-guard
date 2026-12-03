package io.github.elizabetheldhose.forensic.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import io.github.elizabetheldhose.forensic.support.MutableClock;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import io.github.elizabetheldhose.forensic.support.TestContainers;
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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The full application under the {@code demo} profile.
 *
 * <p>It runs on its OWN database, {@code limely_demo}, on the shared PostgreSQL container: the demo profile adds one
 * Flyway location (the cleanup exception to the append-only ledger), and a function in the database is global, so
 * sharing the other tests' database would leak the exception into them. Redis uses logical database 1 for the same
 * reason. No OTP secret is configured on purpose: the demo must start without one.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "aws.opensearch.endpoint=https://localhost",
        "aws.s3.bucket-name=test-bucket",
        "spring.jpa.hibernate.ddl-auto=validate",
        "limely.trust.housekeeping.enabled=false",
        // The seeded past order is paid by the real executor against the fake processor, over loopback.
        "limely.payments.processor.base-url=http://localhost:${local.server.port}/fake-processor",
        "limely.assistant.agent-key-encryption-key=" + IntegrationTestSupport.AGENT_KEY_B64,
        // The reconciler closes a task once its payment has settled, as it does in the real demo.
        "limely.assistant.reconciler-enabled=true",
        "limely.assistant.gate-base-url=http://localhost:${local.server.port}",
        "limely.demo.cleanup-enabled=false",
        "limely.demo.proxy-secret=" + DemoTestSupport.PROXY_SECRET
})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
@Import(TestAuthConfig.class)
public abstract class DemoTestSupport {
    public static final String PROXY_SECRET = "test-proxy-secret-0123456789";
    private static final Pattern COOKIE_VALUE = Pattern.compile("limely_sid=([^;]*)");
    private static volatile String demoUrl;

    @DynamicPropertySource
    static void demoProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DemoTestSupport::demoDatabaseUrl);
        registry.add("spring.datasource.username", TestContainers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", TestContainers.POSTGRES::getPassword);
        // Small on purpose: every cached Spring context keeps its pool open, and the shared container allows 100 connections.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
        registry.add("spring.data.redis.host", TestContainers.REDIS::getHost);
        registry.add("spring.data.redis.port", () -> TestContainers.REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.database", () -> "1");
    }

    /** Creates {@code limely_demo} once and returns its JDBC URL. */
    static synchronized String demoDatabaseUrl() {
        if (demoUrl == null) {
            try (Connection connection = DriverManager.getConnection(TestContainers.POSTGRES.getJdbcUrl(),
                    TestContainers.POSTGRES.getUsername(), TestContainers.POSTGRES.getPassword());
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE limely_demo");
            } catch (SQLException alreadyThere) {
                // created by an earlier context in this run
            }
            demoUrl = TestContainers.POSTGRES.getJdbcUrl()
                    .replaceFirst("/" + Pattern.quote(TestContainers.POSTGRES.getDatabaseName()) + "(\\?|$)",
                            "/limely_demo$1");
        }
        return demoUrl;
    }

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper objectMapper;
    @Autowired protected StringRedisTemplate redis;
    @Autowired protected MutableClock clock;
    @LocalServerPort protected int port;

    @BeforeEach
    protected void resetDemoState() {
        clock.reset();
        wipeUsers();
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.execute("TRUNCATE fake_processor.charge");
    }

    /** Empties every table a user's data lands in (never the catalog). Only ever runs on the demo test database. */
    protected void wipeUsers() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("limely_demo");
        jdbc.execute("ALTER TABLE ledger_entry DISABLE TRIGGER ledger_entry_no_truncate");
        try {
            jdbc.execute("TRUNCATE ledger_entry, ledger_head, used_nonce, payment_outbox, payment_attempt, "
                    + "cart_snapshot_line, cart_snapshot, mandate_period, mandate, agent_private_key, agent_key, "
                    + "assistant_task_event, assistant_llm_call, assistant_task_added, assistant_pending_addition, "
                    + "assistant_task_baseline, assistant_task, cart_item, cart, shopper_session, user_address, app_user "
                    + "RESTART IDENTITY CASCADE");
        } finally {
            jdbc.execute("ALTER TABLE ledger_entry ENABLE TRIGGER ledger_entry_no_truncate");
        }
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** "Try the demo" from the given client IP (sent the way the Next.js proxy sends it). */
    protected MvcResult startDemo(String ip) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/demo/start");
        if (ip != null) {
            request.header(ClientIpResolver.SECRET_HEADER, PROXY_SECRET).header(ClientIpResolver.IP_HEADER, ip);
        }
        return mockMvc.perform(request).andReturn();
    }

    /** Starts a demo for a fresh IP and returns the session token; expects 201. */
    protected String startDemoToken() throws Exception {
        MvcResult result = startDemo(nextIp());
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return tokenFrom(result.getResponse().getHeader("Set-Cookie"));
    }

    private static int ipCounter;

    protected static synchronized String nextIp() {
        ipCounter++;
        return "198.51.100." + (ipCounter % 250 + 1) + "";
    }

    protected static String tokenFrom(String setCookie) {
        assertThat(setCookie).as("Set-Cookie").isNotNull();
        Matcher matcher = COOKIE_VALUE.matcher(setCookie);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    protected static Cookie cookie(String token) {
        return new Cookie("limely_sid", token);
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    protected JsonNode getJson(String path, String token) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (token != null) {
            request.cookie(cookie(token));
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as(path + " " + result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    protected JsonNode postJson(String path, String token, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        if (token != null) {
            request.cookie(cookie(token));
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as(path + " " + result.getResponse().getContentAsString())
                .isLessThan(300);
        return json(result);
    }

    protected long userIdOf(String token) throws Exception {
        return getJson("/api/me", token).get("id").asLong();
    }
}
