package io.github.elizabetheldhose.forensic.security;

import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP, so a missing Origin is really missing. */
class OriginCheckIntegrationTest extends IntegrationTestSupport {

    @BeforeEach
    void catalog() {
        product("tomato", "Tomato", 3000, null, 50, true);
    }

    @Test
    void allowedOriginPasses() throws Exception {
        assertThat(send("POST", "/api/cart/items", "http://localhost:3000").statusCode()).isEqualTo(200);
        assertThat(send("POST", "/api/auth/otp/request", "http://localhost:3000", "{\"phone\":\"+919845122107\"}")
                .statusCode()).isEqualTo(202);
    }

    @Test
    void foreignOriginIsRejectedOnEveryStateChangingMethod() throws Exception {
        for (String method : new String[] {"POST", "PATCH", "PUT", "DELETE"}) {
            for (String path : new String[] {"/api/cart/items", "/api/auth/otp/request", "/api/auth/logout", "/api/me"}) {
                HttpResponse<String> response = send(method, path, "https://evil.example");
                assertThat(response.statusCode()).as(method + " " + path).isEqualTo(403);
                assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                        type -> assertThat(type).startsWith("application/problem+json"));
            }
        }
        assertThat(send("POST", "/api/cart/items", "null").statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/cart/items", "http://localhost:3000.evil.example").statusCode()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shopper_session", Long.class)).isZero();
        assertThat(otpSender.sendCount()).isZero();
    }

    @Test
    void missingOriginIsRejected() throws Exception {
        assertThat(send("POST", "/api/cart/items", null).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/auth/logout", null).statusCode()).isEqualTo(403);
    }

    @Test
    void readsAreNotChecked() throws Exception {
        assertThat(send("GET", "/api/cart", null).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/products", null).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/me", null).statusCode()).isEqualTo(401);
        // (A GET with a foreign Origin is refused by the existing CORS rules, not by this filter.)
    }

    @Test
    void investigatorApiIsExempt() throws Exception {
        // Not cookie-authenticated and called by non-browser clients; its own validation answers.
        HttpResponse<String> response = send("POST", "/api/v1/reports/search", null, "{}");
        assertThat(response.statusCode()).isNotEqualTo(403);
    }

    private HttpResponse<String> send(String method, String path, String origin) throws Exception {
        return send(method, path, origin, "{\"productSlug\":\"tomato\"}");
    }

    private HttpResponse<String> send(String method, String path, String origin, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json");
        if (origin != null) {
            builder.header("Origin", origin);
        }
        builder.method(method, "GET".equals(method) ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
