package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.UUID;

/**
 * The only way the application talks to the payment processor: plain HTTP, never a Java call, with
 * a hard client timeout (default 5 s). The processor key is the idempotency key: sending a charge
 * twice with the same key never charges twice.
 *
 * <p>Only an explicit DECLINED answer is a definitive failure. A timeout, a connection error, a 5xx
 * or anything unexpected is {@link Kind#TRANSIENT}: the charge may or may not have happened.</p>
 */
@Slf4j
@Component
public class ProcessorClient {
    public enum Kind { SUCCEEDED, DECLINED, NOT_FOUND, TRANSIENT }

    public record Result(Kind kind, String detail) {
        static Result of(Kind kind) {
            return new Result(kind, null);
        }

        static Result transientFailure(String detail) {
            return new Result(Kind.TRANSIENT, detail);
        }
    }

    private final PaymentProperties properties;
    private final Environment environment;
    private final ObjectMapper json;
    private final HttpClient http;

    public ProcessorClient(PaymentProperties properties, Environment environment, ObjectMapper json) {
        this.properties = properties;
        this.environment = environment;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.processor().connectTimeout())
                .build();
    }

    /** POST /charges. Safe to repeat with the same key. */
    public Result charge(UUID key, long amountPaise, String currency) {
        String body = "{\"key\":\"" + key + "\",\"amountPaise\":" + amountPaise + ",\"currency\":\"" + currency + "\"}";
        HttpRequest request = request("/charges")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return send(request, false);
    }

    /** GET /charges/{key}: what the processor holds for this key. */
    public Result query(UUID key) {
        return send(request("/charges/" + key).GET().build(), true);
    }

    private HttpRequest.Builder request(String path) {
        // Resolved at call time so a test can point the URL at ${local.server.port}.
        String base = environment.resolvePlaceholders(properties.processor().baseUrl()).replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path))
                .timeout(properties.processor().readTimeout())
                .header("Accept", "application/json");
    }

    private Result send(HttpRequest request, boolean isQuery) {
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException timeout) {
            return Result.transientFailure("timeout after " + properties.processor().readTimeout());
        } catch (IOException failure) {
            return Result.transientFailure("connection error: " + failure.getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Result.transientFailure("interrupted");
        } catch (RuntimeException failure) {
            return Result.transientFailure("client error: " + failure.getClass().getSimpleName());
        }
        int status = response.statusCode();
        if (status >= 500) {
            return Result.transientFailure("HTTP " + status);
        }
        if (isQuery && status == 404) {
            return Result.of(Kind.NOT_FOUND);
        }
        String reported = reportedStatus(response.body());
        if (status == 200 && "SUCCEEDED".equals(reported)) {
            return Result.of(Kind.SUCCEEDED);
        }
        if ((status == 402 || (isQuery && status == 200)) && "DECLINED".equals(reported)) {
            return Result.of(Kind.DECLINED);
        }
        return Result.transientFailure("unexpected answer: HTTP " + status);
    }

    private String reportedStatus(String body) {
        try {
            JsonNode node = json.readTree(body);
            return node.hasNonNull("status") ? node.get("status").asText() : null;
        } catch (IOException | RuntimeException notJson) {
            return null;
        }
    }
}
