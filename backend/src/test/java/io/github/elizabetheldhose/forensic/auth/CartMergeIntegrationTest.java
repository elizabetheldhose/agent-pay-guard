package io.github.elizabetheldhose.forensic.auth;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The guest-to-user cart merge performed at sign-in. */
class CartMergeIntegrationTest extends IntegrationTestSupport {
    private static final String PHONE = "+919845122107";

    @BeforeEach
    void catalog() {
        product("tomato", "Tomato", 3000, null, 50, true);
        product("onion", "Onion", 4000, null, 50, true);
        product("mango", "Mango", 9000, null, 50, true);
    }

    @Test
    void guestCartIsReassignedWhenTheUserHasNone() throws Exception {
        String guest = startSession("tomato", 2);
        long guestCartId = jdbc.queryForObject("SELECT id FROM cart", Long.class);

        JsonNode merge = json(signIn(PHONE, guest)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isFalse();
        assertThat(merge.get("linesAdded").asInt()).isZero();

        Map<String, Object> cart = jdbc.queryForMap("SELECT id, session_id, user_id, version FROM cart");
        assertThat(cart.get("id")).isEqualTo(guestCartId);
        assertThat(cart.get("session_id")).isNull();
        assertThat(cart.get("user_id")).isNotNull();
        assertThat((Long) cart.get("version")).isEqualTo(2L);
    }

    @Test
    void noGuestCartMeansNothingToMerge() throws Exception {
        String user = signInToken(PHONE, null);
        addItem(user, "tomato", 1);
        signInToken("+919845100000", null);
        JsonNode merge = json(signIn(PHONE, null)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isFalse();
        assertThat(getCart(user).get("itemCount").asInt()).isEqualTo(1);
    }

    @Test
    void duplicatesTakeTheLargerQuantityAndKeepTheUserPrice() throws Exception {
        String user = signInToken(PHONE, null);
        addItem(user, "tomato", 2);
        addItem(user, "onion", 6);
        long versionBefore = getCart(user).get("version").asLong();
        // The user saw tomato at an older price; the guest saw today's.
        jdbc.update("UPDATE cart_item SET price_at_add_paise = 2500 WHERE product_id = "
                + "(SELECT id FROM product WHERE slug = 'tomato')");

        String guest = startSession("tomato", 5);
        addItem(guest, "onion", 3);
        addItem(guest, "mango", 1);

        JsonNode merge = json(signIn(PHONE, guest)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isTrue();
        assertThat(merge.get("linesAdded").asInt()).isEqualTo(1);
        assertThat(merge.get("linesCapped").asInt()).isZero();

        JsonNode cart = getCart(user);
        Map<String, JsonNode> lines = bySlug(cart);
        assertThat(lines.get("tomato").get("quantity").asInt()).isEqualTo(5);
        assertThat(lines.get("tomato").get("priceAtAddPaise").asInt()).isEqualTo(2500);
        assertThat(lines.get("onion").get("quantity").asInt()).isEqualTo(6);
        assertThat(lines.get("mango").get("quantity").asInt()).isEqualTo(1);
        assertThat(cart.get("version").asLong()).isEqualTo(versionBefore + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart WHERE session_id IS NOT NULL", Long.class)).isZero();
    }

    @Test
    void mergedQuantitiesAreCappedAtStockAndTheLineLimit() throws Exception {
        String user = signInToken(PHONE, null);
        addItem(user, "tomato", 1);
        addItem(user, "onion", 9);

        String guest = startSession("tomato", 8);
        addItem(guest, "onion", 10);
        addItem(guest, "mango", 7);
        // Stock dropped after the guest added them.
        jdbc.update("UPDATE product SET stock_qty = 3 WHERE slug IN ('tomato', 'mango')");

        JsonNode merge = json(signIn(PHONE, guest)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isTrue();
        assertThat(merge.get("linesAdded").asInt()).isEqualTo(1);
        assertThat(merge.get("linesCapped").asInt()).isEqualTo(2);

        Map<String, JsonNode> lines = bySlug(getCart(user));
        assertThat(lines.get("tomato").get("quantity").asInt()).isEqualTo(3);
        assertThat(lines.get("onion").get("quantity").asInt()).isEqualTo(10);
        assertThat(lines.get("mango").get("quantity").asInt()).isEqualTo(3);
    }

    @Test
    void inactiveAndSoldOutProductsAreKeptButNotBilled() throws Exception {
        String user = signInToken(PHONE, null);
        addItem(user, "tomato", 1);

        String guest = startSession("onion", 4);
        addItem(guest, "mango", 2);
        jdbc.update("UPDATE product SET active = false WHERE slug = 'onion'");
        jdbc.update("UPDATE product SET stock_qty = 0 WHERE slug = 'mango'");

        JsonNode merge = json(signIn(PHONE, guest)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isTrue();
        assertThat(merge.get("linesAdded").asInt()).isEqualTo(2);
        assertThat(merge.get("linesCapped").asInt()).isZero();

        JsonNode cart = getCart(user);
        Map<String, JsonNode> lines = bySlug(cart);
        assertThat(lines).containsOnlyKeys("tomato", "onion", "mango");
        assertThat(lines.get("onion").get("available").asBoolean()).isFalse();
        assertThat(lines.get("onion").get("quantity").asInt()).isEqualTo(4);
        assertThat(lines.get("mango").get("available").asBoolean()).isFalse();
        assertThat(cart.get("itemCount").asInt()).isEqualTo(1);
        assertThat(cart.get("bill").get("itemTotalPaise").asLong()).isEqualTo(3000);
    }

    @Test
    void anEmptiedGuestCartIsDiscarded() throws Exception {
        String user = signInToken(PHONE, null);
        addItem(user, "tomato", 1);
        String guest = startSession("onion", 1);
        long version = getCart(guest).get("version").asLong();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/cart/items/onion").param("expectedVersion", String.valueOf(version))
                .cookie(cookie(guest)));

        JsonNode merge = json(signIn(PHONE, guest)).get("cartMerge");
        assertThat(merge.get("merged").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart", Long.class)).isEqualTo(1);
        assertThat(getCart(user).get("itemCount").asInt()).isEqualTo(1);
    }

    private static Map<String, JsonNode> bySlug(JsonNode cart) {
        Map<String, JsonNode> lines = new HashMap<>();
        cart.get("lines").forEach(line -> lines.put(line.get("slug").asText(), line));
        return lines;
    }
}
