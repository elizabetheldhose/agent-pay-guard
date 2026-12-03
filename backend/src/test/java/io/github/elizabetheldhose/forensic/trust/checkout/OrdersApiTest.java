package io.github.elizabetheldhose.forensic.trust.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The Orders API: paid orders of both payers, filtered, paged, and never anyone else's. */
class OrdersApiTest extends CheckoutTestSupport {
    private UUID agentOrder1;
    private UUID myOrder;
    private UUID agentOrder2;

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);
        freezeClock();
        agentOrder1 = approvedAttempt();                 // paid by the agent: 1 carrot
        settlePayments();
        advance(Duration.ofMinutes(1));
        addItem(user.token(), "carrot", 2);              // 2 carrots = 20000 (free delivery) + 900 handling
        myOrder = payOk(user, 20_900);
        settlePayments();
        advance(Duration.ofMinutes(1));
        ensureInCart(user, "carrot", 1);
        agentOrder2 = approvedAttempt();
        settlePayments();
    }

    private List<String> ids(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("orders").forEach(o -> out.add(o.get("id").asText()));
        return out;
    }

    @Test
    void allListsEveryPaidOrderNewestFirstWithItsPayer() throws Exception {
        JsonNode page = json(getAs(user, "/api/orders"));

        assertThat(ids(page)).containsExactly(agentOrder2.toString(), myOrder.toString(), agentOrder1.toString());
        assertThat(page.get("orders").get(0).get("payer").asText()).isEqualTo("AGENT");
        assertThat(page.get("orders").get(0).get("payerLabel").asText()).isEqualTo("Grocery helper");
        assertThat(page.get("orders").get(1).get("payer").asText()).isEqualTo("USER");
        assertThat(page.get("orders").get(1).get("payerLabel").asText()).isEqualTo("You");
        assertThat(page.get("orders").get(1).get("itemCount").asInt()).isEqualTo(2);
        assertThat(page.get("nextBefore").isNull()).isTrue();
    }

    @Test
    void theManagedAssistantIsLabelledLimelyAssistant() throws Exception {
        jdbc.update("UPDATE agent_key SET managed = TRUE WHERE agent_id = ?::uuid", agent.id().toString());

        JsonNode page = json(getAs(user, "/api/orders?payer=agents"));

        assertThat(page.get("orders").get(0).get("payerLabel").asText()).isEqualTo("Limely Assistant");
    }

    @Test
    void theFiltersReturnTheRightSets() throws Exception {
        assertThat(ids(json(getAs(user, "/api/orders?payer=agents"))))
                .containsExactly(agentOrder2.toString(), agentOrder1.toString());
        assertThat(ids(json(getAs(user, "/api/orders?payer=me")))).containsExactly(myOrder.toString());
        assertThat(ids(json(getAs(user, "/api/orders?payer=all")))).hasSize(3);
        assertThat(getAs(user, "/api/orders?payer=nobody").getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void unpaidPaymentsAreNotOrders() throws Exception {
        ensureInCart(user, "carrot", 1);
        UUID pending = payOk(user, ONE_ITEM_TOTAL);
        assertThat(ids(json(getAs(user, "/api/orders")))).doesNotContain(pending.toString());
        assertThat(getAs(user, "/api/orders/" + pending).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void cursorPagingWalksTheWholeListWithoutRepeatsOrGaps() throws Exception {
        JsonNode first = json(getAs(user, "/api/orders?limit=2"));
        assertThat(ids(first)).containsExactly(agentOrder2.toString(), myOrder.toString());
        String cursor = first.get("nextBefore").asText();

        JsonNode second = json(getAs(user, "/api/orders?limit=2&before=" + cursor));

        assertThat(ids(second)).containsExactly(agentOrder1.toString());
        assertThat(second.get("nextBefore").isNull()).isTrue();
        assertThat(getAs(user, "/api/orders?before=garbage").getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void theDetailShowsItemsAmountsFeesPayerStatusAndTheRelatedLedgerEntries() throws Exception {
        JsonNode order = json(getAs(user, "/api/orders/" + myOrder));

        assertThat(order.get("id").asText()).isEqualTo(myOrder.toString());
        assertThat(order.get("payer").asText()).isEqualTo("USER");
        assertThat(order.get("payerLabel").asText()).isEqualTo("You");
        assertThat(order.get("status").asText()).isEqualTo("PAID");
        assertThat(order.get("lines")).hasSize(1);
        JsonNode line = order.get("lines").get(0);
        assertThat(line.get("slug").asText()).isEqualTo("carrot");
        assertThat(line.get("quantity").asInt()).isEqualTo(2);
        assertThat(line.get("unitPricePaise").asLong()).isEqualTo(10_000);
        assertThat(line.get("lineTotalPaise").asLong()).isEqualTo(20_000);
        assertThat(order.get("itemTotalPaise").asLong()).isEqualTo(20_000);
        assertThat(order.get("deliveryFeePaise").asLong()).isZero();
        assertThat(order.get("handlingFeePaise").asLong()).isEqualTo(900);
        assertThat(order.get("totalPaise").asLong()).isEqualTo(20_900);
        assertThat(order.get("paidAt").asText()).isNotBlank();
        List<String> types = new ArrayList<>();
        order.get("ledger").forEach(e -> types.add(e.get("type").asText()));
        assertThat(types).containsExactly("CHECKOUT_STARTED", "PAYMENT_EXECUTING", "PAYMENT_SUCCEEDED",
                "PAYMENT_CART_CLEARED");
        assertThat(order.get("ledger").get(0).get("hash").asText()).hasSize(64);
    }

    @Test
    void theDetailOfAnAgentOrderNamesTheAgentAndItsLedger() throws Exception {
        JsonNode order = json(getAs(user, "/api/orders/" + agentOrder1));

        assertThat(order.get("payer").asText()).isEqualTo("AGENT");
        assertThat(order.get("payerLabel").asText()).isEqualTo("Grocery helper");
        List<String> types = new ArrayList<>();
        order.get("ledger").forEach(e -> types.add(e.get("type").asText()));
        assertThat(types).contains("ATTEMPT_DECIDED", "PAYMENT_SUCCEEDED");
    }

    @Test
    void aUserNeverSeesAnotherUsersOrders() throws Exception {
        User other = newUser();
        addItem(other.token(), "carrot", 1);
        UUID theirs = payOk(other, ONE_ITEM_TOTAL);
        settlePayments();

        assertThat(ids(json(getAs(other, "/api/orders")))).containsExactly(theirs.toString());
        assertThat(ids(json(getAs(user, "/api/orders")))).doesNotContain(theirs.toString()).hasSize(3);
        for (UUID mine : List.of(agentOrder1, myOrder, agentOrder2)) {
            assertThat(getAs(other, "/api/orders/" + mine).getResponse().getStatus()).as(mine.toString()).isEqualTo(404);
        }
        assertThat(getAs(user, "/api/orders/" + theirs).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs(user, "/api/orders/not-a-uuid").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void guestsAreRefused() throws Exception {
        assertThat(mockMvc.perform(get("/api/orders")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(get("/api/orders/" + myOrder)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }
}
