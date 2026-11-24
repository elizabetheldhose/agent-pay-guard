package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The read endpoints the Limits page and the dev-agent CLI use. */
class PaymentEndpointsTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(1_000_000);
    }

    @Test
    void theUserSeesRecentPaymentsWithTheirExecutionStateNewestFirst() throws Exception {
        UUID paid = approvedAttempt();
        executor.pollOnce();
        ensureInCart(user, "carrot", 1);   // the paid order took the carrot out of the cart
        UUID waiting = approvedAttempt();

        JsonNode payments = userGet(user, "/api/trust/payments");

        assertThat(payments).hasSize(2);
        assertThat(payments.get(0).get("attemptId").asText()).isEqualTo(waiting.toString());
        assertThat(payments.get(0).get("executionState").asText()).isEqualTo("PENDING");
        assertThat(payments.get(1).get("attemptId").asText()).isEqualTo(paid.toString());
        assertThat(payments.get(1).get("executionState").asText()).isEqualTo("SUCCEEDED");
        assertThat(payments.get(1).get("amountPaise").asLong()).isEqualTo(ONE_ITEM_TOTAL);
        assertThat(payments.get(1).get("agentName").asText()).isEqualTo("Grocery helper");
        assertThat(payments.get(1).get("reservedPeriodStart").asText()).isNotBlank();
        assertThat(payments.get(1).get("executedAt").isNull()).isFalse();
        assertThat(payments.get(0).get("executedAt").isNull()).isTrue();
    }

    @Test
    void paymentsArePrivateToTheirOwnerAndNeedASignedInUser() throws Exception {
        approvedAttempt();
        User stranger = newUser();

        assertThat(userGet(stranger, "/api/trust/payments")).isEmpty();
        assertThat(mockMvc.perform(get("/api/trust/payments")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void anAgentCanReadTheStatusOfItsOwnAttemptWithASignature() throws Exception {
        UUID attempt = approvedAttempt();
        assertThat(json(statusOf(agent, attempt)).get("executionState").asText()).isEqualTo("PENDING");

        executor.pollOnce();
        JsonNode status = json(statusOf(agent, attempt));

        assertThat(status.get("attemptId").asText()).isEqualTo(attempt.toString());
        assertThat(status.get("state").asText()).isEqualTo("APPROVED");
        assertThat(status.get("executionState").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void theStatusReadRefusesBadSignaturesStaleTimestampsAndOtherAgentsAttempts() throws Exception {
        UUID attempt = approvedAttempt();
        TestAgent other = registerAgent(user, "Other helper");

        HttpResponse<String> forged = statusRaw(agent, attempt, nowSeconds(), other.sign("not what was asked"));
        assertThat(forged.statusCode()).isEqualTo(401);

        long stale = nowSeconds() - Duration.ofMinutes(5).toSeconds();
        assertThat(statusRaw(agent, attempt, stale, agent.sign(statusCanonical(attempt, stale))).statusCode())
                .isEqualTo(401);

        assertThat(statusOf(other, attempt).statusCode()).as("someone else's attempt looks like it does not exist")
                .isEqualTo(404);
        assertThat(statusOf(agent, UUID.randomUUID()).statusCode()).isEqualTo(404);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static String statusCanonical(UUID attempt, long timestamp) {
        return "limely-attempt-status-v1\nattemptId=" + attempt + "\ntimestamp=" + timestamp;
    }

    private HttpResponse<String> statusOf(TestAgent signer, UUID attempt) throws Exception {
        long timestamp = nowSeconds();
        return statusRaw(signer, attempt, timestamp, signer.sign(statusCanonical(attempt, timestamp)));
    }

    private HttpResponse<String> statusRaw(TestAgent signer, UUID attempt, long timestamp, String signature)
            throws Exception {
        return http.send(agentRequest("/api/trust/agent/attempts/" + attempt)
                .header("X-Agent-Id", signer.id().toString())
                .header("X-Signature", signature)
                .header("X-Timestamp", Long.toString(timestamp))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }
}
