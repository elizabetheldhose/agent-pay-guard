package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyTest extends TrustTestSupport {
    private User user;
    private TestAgent agent;
    private String mandateId;

    @BeforeEach
    void setUp() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        user = newUser();
        agent = registerAgent(user, "Grocery helper");
        mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), "carrot", 1);
    }

    @Test
    void sameKeyAndPayloadReturnsTheStoredDecisionEvenAfterTheTimestampWentStale() throws Exception {
        clock.set(clock.instant());
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        JsonNode first = objectMapper.readTree(submit(agent, "key-same-0001", attempt).body());
        assertDecision(first, "APPROVED", null);

        clock.set(clock.instant().plus(Duration.ofMinutes(5)));
        HttpResponse<String> again = submit(agent, "key-same-0001", attempt);

        assertThat(again.statusCode()).isEqualTo(200);
        JsonNode second = objectMapper.readTree(again.body());
        assertThat(second.get("attemptId")).isEqualTo(first.get("attemptId"));
        assertDecision(second, "APPROVED", null);
        assertThat(attemptCount()).isEqualTo(1);
        assertThat(spent(mandateId)).as("reserved once").isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void storedRejectionIsReturnedAsIs() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent)).withAmount(1);
        JsonNode first = objectMapper.readTree(submit(agent, "key-reject-01", attempt).body());
        assertDecision(first, "REJECTED", "PRICE_MISMATCH");

        JsonNode second = objectMapper.readTree(submit(agent, "key-reject-01", attempt).body());

        assertThat(second.get("attemptId")).isEqualTo(first.get("attemptId"));
        assertDecision(second, "REJECTED", "PRICE_MISMATCH");
    }

    @Test
    void sameKeyWithADifferentPayloadIsAConflict() throws Exception {
        Snapshot snapshot = snapshot(agent);
        assertThat(submit(agent, "key-conflict1", attemptFor(mandateId, snapshot)).statusCode()).isEqualTo(200);

        HttpResponse<String> different = submit(agent, "key-conflict1", attemptFor(mandateId, snapshot));

        assertThat(different.statusCode()).isEqualTo(409);
        assertThat(different.body()).contains("idempotency_conflict");
        assertThat(attemptCount()).isEqualTo(1);
    }

    @Test
    void sameKeyFromAnotherAgentIsAConflict() throws Exception {
        TestAgent other = registerAgent(user, "Other helper");
        String otherMandate = simpleMandate(user, other, 100_000);
        assertThat(submit(agent, "key-shared-01", attemptFor(mandateId, snapshot(agent))).statusCode()).isEqualTo(200);

        assertThat(submit(other, "key-shared-01", attemptFor(otherMandate, snapshot(other))).statusCode())
                .isEqualTo(409);
    }

    @Test
    void storedDecisionIsNeverReturnedWithoutAValidSignature() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        assertThat(submit(agent, "key-sigfirst1", attempt).statusCode()).isEqualTo(200);

        HttpResponse<String> unsigned = submitSigned(agent, "key-sigfirst1", attempt.json(),
                new TestAgent(agent.id(), java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair())
                        .sign(attempt.canonical()));

        assertThat(unsigned.statusCode()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(unsigned.body());
        assertThat(body.get("attemptId").isNull()).isTrue();
        assertThat(body.get("failedCheck").asText()).isEqualTo("SIGNATURE");
        assertThat(body.get("remainingThisWeekPaise").isNull()).isTrue();
    }

    @Test
    void concurrentRequestsWithOneKeyProduceOneAttempt() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(() -> submit(agent, "key-parallel1", attempt));
        }

        List<HttpResponse<String>> responses = runConcurrently(tasks);

        List<String> ids = new ArrayList<>();
        for (HttpResponse<String> response : responses) {
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            JsonNode body = objectMapper.readTree(response.body());
            assertDecision(body, "APPROVED", null);
            ids.add(body.get("attemptId").asText());
        }
        assertThat(ids).containsOnly(ids.getFirst());
        assertThat(attemptCount()).isEqualTo(1);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }
}
