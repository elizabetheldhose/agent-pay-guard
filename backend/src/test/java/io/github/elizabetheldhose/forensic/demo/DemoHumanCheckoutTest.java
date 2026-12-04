package io.github.elizabetheldhose.forensic.demo;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Human checkout inside the hosted demo: the pieces that only meet here. A demo visitor can pay for their own cart
 * through the same pipeline and processor as the seeded history order, the demo's free-text and scenario guards do
 * not get in the way, and the Orders API tells the two payers apart.
 */
class DemoHumanCheckoutTest extends DemoTestSupport {

    private JsonNode orders(String token, String payer) throws Exception {
        return getJson("/api/orders?payer=" + payer, token);
    }

    private long addToCart(String token, String slug, int quantity) throws Exception {
        postJson("/api/cart/items", token, "{\"productSlug\":\"" + slug + "\",\"quantity\":" + quantity + "}");
        return getJson("/api/cart", token).get("bill").get("toPayPaise").asLong();
    }

    private UUID pay(String token, long total) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/checkout").cookie(cookie(token))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedTotalPaise\":" + total + "}")).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(202);
        return UUID.fromString(json(result).get("paymentId").asText());
    }

    private String awaitSettled(String token, UUID payment) throws Exception {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        String state = "";
        while (System.nanoTime() < deadline) {
            state = getJson("/api/checkout/payments/" + payment, token).get("executionState").asText();
            if (!state.equals("PENDING") && !state.equals("EXECUTING")) {
                return state;
            }
            Thread.sleep(100);
        }
        return state;
    }

    @Test
    void aDemoVisitorPaysTheirOwnCartAndSeesItAsAMeOrderNextToTheSeededAgentOrder() throws Exception {
        String token = startDemoToken();

        // The seeded history order is the agent's: it shows under Agents and not under Me.
        JsonNode agents = orders(token, "agents").get("orders");
        assertThat(agents).hasSize(1);
        assertThat(agents.get(0).get("payer").asText()).isEqualTo("AGENT");
        assertThat(agents.get(0).get("payerLabel").asText()).isEqualTo("Limely Assistant");
        assertThat(agents.get(0).get("itemCount").asInt()).isEqualTo(
                DemoSeeder.PAST_ORDER.values().stream().mapToInt(Integer::intValue).sum());
        assertThat(orders(token, "me").get("orders")).isEmpty();
        assertThat(getJson("/api/checkout", token).get("blocker").isNull()).as("nothing blocks paying").isTrue();

        long total = addToCart(token, "robusta-banana", 2);
        UUID payment = pay(token, total);
        assertThat(awaitSettled(token, payment)).isEqualTo("SUCCEEDED");

        JsonNode mine = orders(token, "me").get("orders");
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("id").asText()).isEqualTo(payment.toString());
        assertThat(mine.get(0).get("payer").asText()).isEqualTo("USER");
        assertThat(mine.get(0).get("payerLabel").asText()).isEqualTo("You");
        assertThat(mine.get(0).get("totalPaise").asLong()).isEqualTo(total);
        assertThat(orders(token, "agents").get("orders")).hasSize(1);
        assertThat(orders(token, "all").get("orders")).hasSize(2);
        assertThat(getJson("/api/cart", token).get("itemCount").asInt()).as("cart cleared").isZero();
        assertThat(getJson("/api/orders/" + payment, token).get("status").asText()).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_processor.charge WHERE status = 'SUCCEEDED'",
                Long.class)).as("seeded order + this one, each charged once").isEqualTo(2);
    }

    @Test
    void theDemosFreeTextAndScenarioGuardsDoNotBlockHumanCheckout() throws Exception {
        String token = startDemoToken();

        MvcResult freeText = mockMvc.perform(post("/api/assistant/tasks").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"buy me a scooter\"}")).andReturn();
        assertThat(freeText.getResponse().getStatus()).isEqualTo(403);
        assertThat(json(freeText).get("code").asText()).isEqualTo("demo_free_text_disabled");

        long total = addToCart(token, "robusta-banana", 1);
        assertThat(awaitSettled(token, pay(token, total))).isEqualTo("SUCCEEDED");
    }

    @Test
    void aPaidHumanOrderIsNotAnotherUsersOrder() throws Exception {
        String first = startDemoToken();
        String second = startDemoToken();
        UUID payment = pay(first, addToCart(first, "robusta-banana", 1));
        assertThat(awaitSettled(first, payment)).isEqualTo("SUCCEEDED");

        assertThat(orders(second, "me").get("orders")).isEmpty();
        assertThat(mockMvc.perform(get("/api/orders/" + payment).cookie(cookie(second))).andReturn()
                .getResponse().getStatus()).isEqualTo(404);
    }
}
