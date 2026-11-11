package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The fake processor behaves like an external system: unique keys, stored results, faults on command. */
class FakeProcessorTest extends PaymentTestSupport {

    private HttpResponse<String> charge(UUID key, long amount) throws Exception {
        return send("POST", "/fake-processor/charges",
                "{\"key\":\"" + key + "\",\"amountPaise\":" + amount + ",\"currency\":\"INR\"}");
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = agentRequest(path);
        return http.send((body == null ? request.method(method, HttpRequest.BodyPublishers.noBody())
                : request.method(method, HttpRequest.BodyPublishers.ofString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body());
    }

    @Test
    void aRepeatedKeyReturnsTheStoredResultAndNeverChargesTwice() throws Exception {
        UUID key = UUID.randomUUID();

        HttpResponse<String> first = charge(key, 13_900);
        HttpResponse<String> second = charge(key, 13_900);

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(json(first).get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(processorCharges()).hasSize(1);
        assertThat(processorCharges().getFirst().requestCount()).as("the retry was seen, not charged").isEqualTo(2);
    }

    @Test
    void aKeyReusedForADifferentAmountIsRefused() throws Exception {
        UUID key = UUID.randomUUID();
        charge(key, 13_900);

        assertThat(charge(key, 99).statusCode()).isEqualTo(409);
        assertThat(processorCharges()).hasSize(1);
    }

    @Test
    void aStatusQueryReturnsTheStoredChargeOrNotFound() throws Exception {
        UUID key = UUID.randomUUID();
        assertThat(send("GET", "/fake-processor/charges/" + key, null).statusCode()).isEqualTo(404);

        charge(key, 500);
        HttpResponse<String> found = send("GET", "/fake-processor/charges/" + key, null);

        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(json(found).get("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void aOneShotDeclineAppliesOnceAndTheDeclineIsStoredForThatKey() throws Exception {
        fault("DECLINE", false);
        UUID declined = UUID.randomUUID();
        UUID next = UUID.randomUUID();

        assertThat(charge(declined, 500).statusCode()).isEqualTo(402);
        assertThat(charge(next, 500).statusCode()).as("the fault was used up").isEqualTo(200);
        assertThat(charge(declined, 500).statusCode()).as("a stored decline stays declined").isEqualTo(402);
        assertThat(json(send("GET", "/fake-processor/charges/" + declined, null)).get("status").asText())
                .isEqualTo("DECLINED");
    }

    @Test
    void aStickyFaultStaysUntilCleared() throws Exception {
        fault("ERROR_500_NO_CHARGE", true);

        assertThat(charge(UUID.randomUUID(), 500).statusCode()).isEqualTo(500);
        assertThat(charge(UUID.randomUUID(), 500).statusCode()).isEqualTo(500);
        assertThat(processorCharges()).isEmpty();

        clearFault();
        assertThat(charge(UUID.randomUUID(), 500).statusCode()).isEqualTo(200);
        JsonNode state = json(send("GET", "/fake-processor/faults", null));
        assertThat(state.get("mode").asText()).isEqualTo("NONE");
    }

    @Test
    void aChargeThenTimeoutFaultStoresTheChargeBeforeItStalls() throws Exception {
        fault("CHARGE_THEN_TIMEOUT", false);
        UUID key = UUID.randomUUID();
        var caller = new Thread(() -> {
            try {
                charge(key, 500);
            } catch (Exception ignored) {
                // the caller is not interested in the (late) answer
            }
        });
        caller.start();

        long deadline = System.currentTimeMillis() + 2_000;
        while (processorCharges().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }

        assertThat(processorCharges()).as("stored while the response is still stalling").hasSize(1);
        assertThat(caller.isAlive()).as("the response really is stalled").isTrue();
        caller.join();
    }

    @Test
    void anUnknownFaultModeIsRefused() throws Exception {
        HttpResponse<String> response = send("POST", "/fake-processor/faults", "{\"mode\":\"EXPLODE\"}");

        assertThat(response.statusCode()).isEqualTo(400);
    }
}
