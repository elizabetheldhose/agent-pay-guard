package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** GET /api/me/reorder: what the "Order again" tab shows. */
class ReorderEndpointTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        // user: signed in, a generous mandate, and a carrot in the cart.
        setUpUserAndMandate(1_000_000);
        product("beet", "Beet", 10_000, null, 50, true);
        product("leek", "Leek", 10_000, null, 50, true);
        product("kale", "Kale", 10_000, null, 50, true);
    }

    @Test
    void eachUserSeesOnlyTheirOwnPurchases() throws Exception {
        User other = newUser();
        TestAgent otherAgent = registerAgent(other, "Other helper");
        String otherMandate = simpleMandate(other, otherAgent, 1_000_000);
        addItem(other.token(), "beet", 1);

        buy(agent, mandateId);
        buy(otherAgent, otherMandate);
        settleAll();

        assertThat(slugs(userGet(user, "/api/me/reorder"))).containsExactly("carrot");
        assertThat(slugs(userGet(other, "/api/me/reorder"))).containsExactly("beet");
        // The user comes from the session: a userId parameter changes nothing.
        MvcResult spoof = mockMvc.perform(get("/api/me/reorder").param("userId", String.valueOf(user.id()))
                .cookie(cookie(other.token()))).andReturn();
        assertThat(spoof.getResponse().getStatus()).isEqualTo(200);
        assertThat(slugs(json(spoof))).containsExactly("beet");
    }

    @Test
    void aGuestGets401AndSoDoesAnUnknownSession() throws Exception {
        assertThat(mockMvc.perform(get("/api/me/reorder")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(get("/api/me/reorder").cookie(cookie("not-a-real-session")))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        // A guest cannot borrow someone else's identity through a parameter either.
        assertThat(mockMvc.perform(get("/api/me/reorder").param("userId", String.valueOf(user.id())))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void aUserWithNoPurchasesGetsAnEmptyListAndNothingIsCached() throws Exception {
        User fresh = newUser();

        MvcResult result = mockMvc.perform(get("/api/me/reorder").cookie(cookie(fresh.token()))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result)).isEmpty();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    void onlyPaymentsWhoseMoneyMovedCount() throws Exception {
        // One unresolved payment per user, so each state is reached in turn and the list is checked after every one.
        buy(agent, mandateId);
        settleAll();
        assertThat(slugs(userGet(user, "/api/me/reorder"))).containsExactly("carrot");

        putInCart("beet");
        buy(agent, mandateId);
        fault("DECLINE", false);
        executor.pollOnce(); // really declined at the processor: FAILED
        assertThat(slugs(userGet(user, "/api/me/reorder"))).as("FAILED does not count").containsExactly("carrot");

        putInCart("leek");
        UUID review = buy(agent, mandateId);
        jdbc.update("UPDATE payment_attempt SET execution_state = 'MANUAL_REVIEW' WHERE id = ?", review);
        assertThat(slugs(userGet(user, "/api/me/reorder"))).as("MANUAL_REVIEW does not count")
                .containsExactly("carrot");

        // The user settles the review (a payment stuck in review would block the next one), as not paid.
        manualResolve.enable();
        assertThat(mockMvc.perform(post("/api/trust/payments/" + review + "/resolve").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"FAILED\",\"note\":\"\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);

        putInCart("kale");
        buy(agent, mandateId); // stays PENDING: the executor is not run again
        assertThat(slugs(userGet(user, "/api/me/reorder"))).as("PENDING does not count").containsExactly("carrot");
    }

    @Test
    void productsAreDistinctAndTheMostRecentPurchaseComesFirst() throws Exception {
        buy(agent, mandateId); // carrot
        settleAll();
        advance(Duration.ofMinutes(5));
        putInCart("beet");
        buy(agent, mandateId);
        settleAll();
        advance(Duration.ofMinutes(5));
        putInCart("carrot");
        buy(agent, mandateId); // carrot again, the latest purchase
        settleAll();

        assertThat(slugs(userGet(user, "/api/me/reorder"))).containsExactly("carrot", "beet");
    }

    @Test
    void twoProductsInOneOrderComeInAStableOrder() throws Exception {
        addItem(user.token(), "beet", 1);
        buy(agent, mandateId); // carrot and beet in one snapshot
        settleAll();

        assertThat(slugs(userGet(user, "/api/me/reorder"))).containsExactly("carrot", "beet");
    }

    @Test
    void inactiveProductsAreDroppedButOutOfStockOnesStay() throws Exception {
        addItem(user.token(), "beet", 1);
        buy(agent, mandateId);
        settleAll();
        jdbc.update("UPDATE product SET active = FALSE WHERE slug = 'beet'");
        jdbc.update("UPDATE product SET stock_qty = 0 WHERE slug = 'carrot'");

        JsonNode products = userGet(user, "/api/me/reorder");

        assertThat(slugs(products)).containsExactly("carrot");
        assertThat(products.get(0).get("stockQty").asInt()).isZero();
        assertThat(products.get(0).get("pricePaise").asInt()).isEqualTo(10_000);
        assertThat(products.get(0).get("categorySlug").asText()).isEqualTo("vegetables");
    }

    @Test
    void theLimitIsHonouredAndKeptInRange() throws Exception {
        buy(agent, mandateId); // carrot
        settleAll();
        advance(Duration.ofMinutes(5));
        putInCart("beet");
        buy(agent, mandateId);
        settleAll();

        assertThat(slugs(userGet(user, "/api/me/reorder?limit=1"))).containsExactly("beet");
        assertThat(slugs(userGet(user, "/api/me/reorder?limit=0"))).hasSize(1);
        assertThat(slugs(userGet(user, "/api/me/reorder?limit=500"))).hasSize(2);
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** One APPROVED attempt through the real gate for the cart of the agent's owner; the payment is PENDING. */
    private UUID buy(TestAgent actor, String mandate) throws Exception {
        JsonNode decision = decide(actor, attemptFor(mandate, snapshot(actor)));
        assertDecision(decision, "APPROVED", null);
        return UUID.fromString(decision.get("attemptId").asText());
    }

    /** Runs the executor until every pending payment has an answer, and checks that they all succeeded. */
    private void settleAll() {
        assertThat(settle(5)).as("payments settled").isPositive();
        assertThat(jdbc.queryForList("SELECT DISTINCT execution_state FROM payment_attempt WHERE state = 'APPROVED'",
                String.class)).containsOnly("SUCCEEDED");
    }

    /** The only item in the main test user's cart. */
    private void putInCart(String slug) throws Exception {
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), slug, 1);
    }

    private static List<String> slugs(JsonNode products) {
        List<String> slugs = new ArrayList<>();
        products.forEach(product -> slugs.add(product.get("slug").asText()));
        return slugs;
    }
}
