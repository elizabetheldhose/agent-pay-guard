package io.github.elizabetheldhose.forensic.assistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.agent.ManagedAgentSigner;
import io.github.elizabetheldhose.forensic.trust.attempt.AuthorizationGate;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotLineRequest;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotService;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Talks to the EXISTING gate endpoints over HTTP, signing with the managed agent's key, exactly
 * like an external agent. It never calls the gate's Java API: the gate cannot tell the difference.
 */
@Component
public class GateClient {
    private final AssistantProperties properties;
    private final Environment environment;
    private final ManagedAgentSigner signer;
    private final ObjectMapper json;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();

    public GateClient(AssistantProperties properties, Environment environment, ManagedAgentSigner signer,
                      ObjectMapper json, Clock clock) {
        this.properties = properties;
        this.environment = environment;
        this.signer = signer;
        this.json = json;
        this.clock = clock;
    }

    public record Snapshot(String snapshotId, String snapshotHash, long totalPaise, JsonNode body) {}

    public record Decision(UUID attemptId, String state, String failedCheck, String reason, Long remainingPaise) {}

    /** The gate could not be asked or did not answer usefully. transientFailure: retrying may help. */
    public static class GateException extends RuntimeException {
        private final int status;
        private final boolean transientFailure;

        public GateException(int status, String message, boolean transientFailure) {
            super(message);
            this.status = status;
            this.transientFailure = transientFailure;
        }

        public int status() {
            return status;
        }

        public boolean isTransientFailure() {
            return transientFailure;
        }
    }

    /** A signed request, kept whole so a retry after a network error is byte-for-byte the same request. */
    public record SignedAttempt(String idempotencyKey, UUID agentId, String body, String signature) {}

    /**
     * Freezes only the given quantities (product slug to quantity), never the rest of the cart: the signed v2
     * snapshot request. An assistant task's payment covers what the task added, nothing else.
     */
    public Snapshot snapshot(UUID agentId, Map<String, Integer> lines) {
        String nonce = nonce();
        long timestamp = clock.instant().getEpochSecond();
        List<SnapshotLineRequest> wanted = lines.entrySet().stream()
                .map(e -> new SnapshotLineRequest(e.getKey(), e.getValue())).toList();
        com.fasterxml.jackson.databind.node.ObjectNode bodyNode = json.createObjectNode().put("nonce", nonce)
                .put("timestamp", timestamp);
        com.fasterxml.jackson.databind.node.ArrayNode array = bodyNode.putArray("lines");
        wanted.forEach(line -> array.addObject().put("slug", line.slug()).put("quantity", line.quantity()));
        HttpRequest request = request("/api/trust/cart-snapshots")
                .header("X-Agent-Id", agentId.toString())
                .header("X-Signature", signer.sign(agentId, SnapshotService.canonicalRequest(nonce, timestamp, wanted)))
                .POST(HttpRequest.BodyPublishers.ofString(bodyNode.toString())).build();
        HttpResponse<String> response = send(request);
        JsonNode node = parse(response);
        if (response.statusCode() != 201) {
            throw new GateException(response.statusCode(), detail(node, "Could not freeze the cart."), false);
        }
        return new Snapshot(node.get("snapshotId").asText(), node.get("snapshotHash").asText(),
                node.get("totalPaise").asLong(), node);
    }

    /** Builds and signs the attempt. The amount is the snapshot's total, never anything the model said. */
    public SignedAttempt sign(UUID agentId, UUID mandateId, Snapshot snapshot, String idempotencyKey) {
        AttemptRequest attempt = new AttemptRequest(mandateId.toString(), snapshot.snapshotId(),
                snapshot.snapshotHash(), snapshot.totalPaise(), "INR", nonce(), clock.instant().getEpochSecond());
        String body = "{\"mandateId\":\"" + attempt.mandateId() + "\",\"snapshotId\":\"" + attempt.snapshotId()
                + "\",\"snapshotHash\":\"" + attempt.snapshotHash() + "\",\"amountPaise\":" + attempt.amountPaise()
                + ",\"currency\":\"INR\",\"nonce\":\"" + attempt.nonce() + "\",\"timestamp\":" + attempt.timestamp() + "}";
        return new SignedAttempt(idempotencyKey, agentId, body,
                signer.sign(agentId, AuthorizationGate.canonical(attempt)));
    }

    /** Sends the signed attempt. Safe to repeat: the same idempotency key returns the stored decision. */
    public Decision submit(SignedAttempt signed) {
        HttpRequest request = request("/api/trust/attempts")
                .header("Idempotency-Key", signed.idempotencyKey())
                .header("X-Agent-Id", signed.agentId().toString())
                .header("X-Signature", signed.signature())
                .POST(HttpRequest.BodyPublishers.ofString(signed.body())).build();
        HttpResponse<String> response = send(request);
        JsonNode node = parse(response);
        if (response.statusCode() != 200) {
            throw new GateException(response.statusCode(), detail(node, "InstantTrust did not accept the request."),
                    response.statusCode() >= 500);
        }
        return new Decision(UUID.fromString(node.get("attemptId").asText()), node.get("state").asText(),
                node.path("failedCheck").isNull() ? null : node.path("failedCheck").asText(null),
                node.path("reason").isNull() ? null : node.path("reason").asText(null),
                node.path("remainingThisWeekPaise").isNumber() ? node.get("remainingThisWeekPaise").asLong() : null);
    }

    private HttpRequest.Builder request(String path) {
        String configured = properties.gateBaseUrl();
        String base = configured == null || configured.isBlank()
                ? "http://localhost:" + environment.getProperty("local.server.port",
                environment.getProperty("server.port", "8080"))
                : environment.resolvePlaceholders(configured);
        return HttpRequest.newBuilder(URI.create(base.replaceAll("/+$", "") + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Accept", "application/json");
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GateException(0, "Interrupted while contacting InstantTrust.", true);
        } catch (IOException e) {
            throw new GateException(0, "Could not reach InstantTrust.", true);
        }
    }

    private JsonNode parse(HttpResponse<String> response) {
        try {
            return json.readTree(response.body());
        } catch (IOException e) {
            throw new GateException(response.statusCode(), "InstantTrust sent an unreadable answer.",
                    response.statusCode() >= 500);
        }
    }

    private static String detail(JsonNode node, String fallback) {
        return node.path("detail").asText(fallback);
    }

    private static String nonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
