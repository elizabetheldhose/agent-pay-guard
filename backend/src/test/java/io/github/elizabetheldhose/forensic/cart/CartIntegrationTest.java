package io.github.elizabetheldhose.forensic.cart;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.isA;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Guest cart end to end against real PostgreSQL, with the default per-line cap of 10. */
class CartIntegrationTest extends CartTestSupport {

    // ---- Sessions and cookies -------------------------------------------------------------

    @Test
    void getWithoutCookieReturnsEmptyCartAndCreatesNoSession() throws Exception {
        mockMvc.perform(get("/api/cart"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.lines", hasSize(0)))
                .andExpect(jsonPath("$.itemCount").value(0))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.bill.toPayPaise").value(0))
                .andExpect(jsonPath("$.bill.handlingFeePaise").value(0))
                .andExpect(jsonPath("$.bill.deliveryFeePaise").value(0));
        assertThat(sessionCount()).isZero();
    }

    @Test
    void getWithUnknownOrMalformedCookieCreatesNoSessionAndClearsCookie() throws Exception {
        String unknown = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        for (String token : List.of(unknown, "not-a-token", "x".repeat(43))) {
            mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lines", hasSize(0)))
                    .andExpect(header().string("Set-Cookie", containsString("limely_sid=;")))
                    .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        }
        assertThat(sessionCount()).isZero();
    }

    @Test
    void firstWriteSetsSessionCookieWithSecureAttributes() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        MvcResult result = mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(1))
                .andReturn();

        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie)
                .startsWith("limely_sid=")
                .contains("; Path=/", "; Max-Age=2592000", "; Secure", "; HttpOnly", "; SameSite=Lax");
        assertThat(tokenFrom(setCookie)).hasSize(43);
        assertThat(sessionCount()).isOne();

        // A following write with the cookie reuses the session and does not re-send the cookie.
        mockMvc.perform(post("/api/cart/items").cookie(cookie(tokenFrom(setCookie)))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
        assertThat(sessionCount()).isOne();
    }

    @Test
    void sessionTokenIsStoredOnlyAsSha256Hash() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        String token = startSession("tomato");
        byte[] raw = Base64.getUrlDecoder().decode(token);
        assertThat(raw).hasSize(32); // 256-bit token

        byte[] stored = jdbc.queryForObject("SELECT token_hash FROM shopper_session", byte[].class);
        assertThat(stored).isEqualTo(MessageDigest.getInstance("SHA-256").digest(raw));
        assertThat(stored).isNotEqualTo(raw);
        Long rowsContainingToken = jdbc.queryForObject(
                "SELECT count(*) FROM shopper_session s WHERE row_to_json(s)::text LIKE ?",
                Long.class, "%" + token + "%");
        assertThat(rowsContainingToken).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT expires_at - created_at = interval '30 days' FROM shopper_session", Boolean.class))
                .isTrue();
    }

    @Test
    void cartSurvivesAcrossRequestsAndSessionsAreIsolated() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        product("apple", "Apple", 12000, 14000, 50, true);
        String browserA = startSession("tomato");
        String browserB = startSession("apple");
        assertThat(browserA).isNotEqualTo(browserB);

        mockMvc.perform(get("/api/cart").cookie(cookie(browserA)))
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].slug").value("tomato"));
        mockMvc.perform(get("/api/cart").cookie(cookie(browserB)))
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].slug").value("apple"));
    }

    @Test
    void expiredCookieIsNoSessionAndTheNextWriteStartsAFreshOne() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        String token = startSession("tomato");
        jdbc.update("UPDATE shopper_session SET expires_at = now() - interval '1 minute'");

        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(0)))
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        assertThat(sessionCount()).isOne();

        MvcResult result = mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(1))
                .andReturn();
        assertThat(tokenFrom(result.getResponse().getHeader("Set-Cookie"))).isNotEqualTo(token);
        assertThat(sessionCount()).isEqualTo(2);
    }

    // ---- Add / increment ------------------------------------------------------------------

    @Test
    void incrementAddsUpAndEveryChangeBumpsVersion() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(3))
                .andExpect(jsonPath("$.itemCount").value(3))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.lines[0].lineTotalPaise").value(9000));
    }

    @Test
    void capHoldsAtTenAndAtStock() throws Exception {
        product("rice", "Rice", 5000, null, 100, true);
        product("saffron", "Saffron", 30000, null, 3, true);
        String token = startSession("rice");

        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("rice", 8)))
                .andExpect(jsonPath("$.lines[0].quantity").value(9));
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("rice", 5)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(10))
                .andExpect(jsonPath("$.lines[0].maxQuantity").value(10));

        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("saffron", 10)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[1].quantity").value(3))
                .andExpect(jsonPath("$.lines[1].maxQuantity").value(3));
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("saffron", 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[1].quantity").value(3));

        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("rice", 11)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void twentyParallelIncrementsStopAtTheCapOfTen() throws Exception {
        product("banana", "Banana", 5000, null, 100, true);
        product("tomato", "Tomato", 3000, null, 100, true);
        String token = startSession("banana");

        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> httpPost(token, addBody("tomato", 1)).statusCode());
        }
        assertThat(runConcurrently(tasks)).containsOnly(200);

        JsonNode cart = objectMapper.readTree(httpGet(token).body());
        assertThat(line(cart, "tomato").get("quantity").asInt()).isEqualTo(10);
        assertThat(cart.get("version").asLong()).isEqualTo(21); // every increment is a change
    }

    @Test
    void unknownAndInactiveProductsAre404AndCreateNoSession() throws Exception {
        product("inactive-pear", "Pear", 9000, null, 20, false);
        for (String slug : List.of("missing", "inactive-pear")) {
            mockMvc.perform(post("/api/cart/items")
                            .contentType(MediaType.APPLICATION_JSON).content(addBody(slug, 1)))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.title").value("Product not found"))
                    .andExpect(header().doesNotExist("Set-Cookie"));
        }
        assertThat(sessionCount()).isZero();
    }

    @Test
    void outOfStockIs422AndLeavesCartAndSessionsUntouched() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        product("mango", "Mango", 9000, null, 0, true);

        mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("mango", 1)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Out of stock"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(sessionCount()).isZero();

        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("mango", 1)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.lines", hasSize(1)));
    }

    @Test
    void stockDroppingToZeroAfterAddingIsNeverA500() throws Exception {
        product("tomato", "Tomato", 3000, null, 5, true);
        String token = startSession("tomato");
        jdbc.update("UPDATE product SET stock_qty = 0 WHERE slug = 'tomato'");

        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(2, 1)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.lines[0].available").value(false))
                .andExpect(jsonPath("$.itemCount").value(0));
    }

    @Test
    void invalidRequestsAre400ProblemJson() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        String token = startSession("tomato");
        List<String> badAddBodies = List.of(
                addBody("tomato", 0), "{\"quantity\":1}", "{\"productSlug\":\"\"}", "{not json",
                addBody("x".repeat(121), 1));
        for (String body : badAddBodies) {
            mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value(isA(String.class)));
        }
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("expectedVersion is required."));
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(-1, 1)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(delete("/api/cart/items/tomato").cookie(cookie(token)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("expectedVersion is required."));
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "abc").cookie(cookie(token)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "-1").cookie(cookie(token)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.TEXT_PLAIN).content(addBody("tomato", 1)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // None of the rejected requests changed the cart.
        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.lines[0].quantity").value(1));
    }

    // ---- Set quantity / remove (optimistic locking) ---------------------------------------

    @Test
    void setQuantityWithCurrentVersionUpdatesAndBumpsVersion() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(4, 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(4))
                .andExpect(jsonPath("$.version").value(2));
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(0, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(0)))
                .andExpect(jsonPath("$.version").value(3));
    }

    @Test
    void staleExpectedVersionIs409ProblemJsonAndChangesNothing() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1))); // version 2

        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(5, 1)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Cart changed"))
                .andExpect(jsonPath("$.currentVersion").value(2));
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "1").cookie(cookie(token)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.currentVersion").value(2));

        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
    }

    @Test
    void setQuantityRejectsMoreThanStockAndItemsNotInCart() throws Exception {
        product("tomato", "Tomato", 3000, null, 4, true);
        product("apple", "Apple", 12000, null, 50, true);
        String token = startSession("tomato");

        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(5, 1)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(patch("/api/cart/items/apple").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(2, 1)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Item not in cart"));
        mockMvc.perform(patch("/api/cart/items/missing").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(2, 1)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Product not found"));

        // A failed 404 must not leave the version bumped.
        mockMvc.perform(get("/api/cart").cookie(cookie(token))).andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void deleteRemovesLine() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        product("apple", "Apple", 12000, null, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("apple", 1))); // version 2

        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "2").cookie(cookie(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].slug").value("apple"))
                .andExpect(jsonPath("$.version").value(3));
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "3").cookie(cookie(token)))
                .andExpect(status().isNotFound());
    }

    @Test
    void writesWithoutASessionThatCannotApplyCreateNoSession() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        mockMvc.perform(patch("/api/cart/items/tomato")
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(2, 0)))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "0"))
                .andExpect(status().isNotFound());
        assertThat(sessionCount()).isZero();
    }

    @Test
    void inactiveProductInCartCanStillBeRemoved() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        String token = startSession("tomato");
        jdbc.update("UPDATE product SET active = false WHERE slug = 'tomato'");
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(3, 1)))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "1").cookie(cookie(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(0)));
    }

    // ---- CORS (browser calls arrive via the Next.js rewrite with the page's Origin) ---------

    @Test
    void cartWritesFromTheFrontendOriginPassCorsIncludingPatchAndDelete() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        String origin = "http://localhost:3000";
        MvcResult added = mockMvc.perform(post("/api/cart/items").header("Origin", origin)
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(status().isOk())
                .andReturn();
        String token = tokenFrom(added.getResponse().getHeader("Set-Cookie"));

        mockMvc.perform(patch("/api/cart/items/tomato").header("Origin", origin).cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(setBody(2, 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
        mockMvc.perform(delete("/api/cart/items/tomato").param("expectedVersion", "2")
                        .header("Origin", origin).cookie(cookie(token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/cart/items").header("Origin", "https://evil.example")
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(status().isForbidden());
    }

    // ---- Prices and bill ------------------------------------------------------------------

    @Test
    void priceChangedFlagAndTotalsUseCurrentCatalogPrice() throws Exception {
        product("tomato", "Tomato", 3000, 4000, 50, true);
        product("apple", "Apple", 12000, 14000, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("apple", 1)));
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)));
        jdbc.update("UPDATE product SET price_paise = 3200 WHERE slug = 'tomato'");

        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.lines[0].slug").value("tomato"))
                .andExpect(jsonPath("$.lines[0].priceChanged").value(true))
                .andExpect(jsonPath("$.lines[0].priceAtAddPaise").value(3000))
                .andExpect(jsonPath("$.lines[0].unitPricePaise").value(3200))
                .andExpect(jsonPath("$.lines[0].lineTotalPaise").value(6400))
                .andExpect(jsonPath("$.lines[1].slug").value("apple"))
                .andExpect(jsonPath("$.lines[1].priceChanged").value(false))
                .andExpect(jsonPath("$.bill.itemTotalPaise").value(6400 + 12000));

        // Another "+" keeps the first-seen price, so the note stays until the line is removed.
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("tomato", 1)))
                .andExpect(jsonPath("$.lines[0].priceAtAddPaise").value(3000))
                .andExpect(jsonPath("$.lines[0].priceChanged").value(true));
    }

    @Test
    void billMathIncludingFreeDeliveryThreshold() throws Exception {
        product("ghee", "Ghee", 9900, 12000, 50, true);
        product("chilli", "Chilli", 100, null, 50, true);
        String token = startSession("ghee");

        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.bill.itemTotalPaise").value(9900))
                .andExpect(jsonPath("$.bill.mrpTotalPaise").value(12000))
                .andExpect(jsonPath("$.bill.deliveryFeePaise").value(3000))
                .andExpect(jsonPath("$.bill.freeDelivery").value(false))
                .andExpect(jsonPath("$.bill.freeDeliveryShortfallPaise").value(10000))
                .andExpect(jsonPath("$.bill.handlingFeePaise").value(900))
                .andExpect(jsonPath("$.bill.toPayPaise").value(9900 + 3000 + 900))
                .andExpect(jsonPath("$.bill.savingsPaise").value(2100))
                .andExpect(jsonPath("$.bill.toPayPaise").value(isA(Integer.class)));

        // 19800 paise: ₹1 short of the 19900 threshold, so delivery is still charged.
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("ghee", 1)))
                .andExpect(jsonPath("$.bill.itemTotalPaise").value(19800))
                .andExpect(jsonPath("$.bill.deliveryFeePaise").value(3000))
                .andExpect(jsonPath("$.bill.freeDeliveryShortfallPaise").value(100));

        // Exactly 19900: delivery is waived.
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                        .contentType(MediaType.APPLICATION_JSON).content(addBody("chilli", 1)))
                .andExpect(jsonPath("$.bill.itemTotalPaise").value(19900))
                .andExpect(jsonPath("$.bill.deliveryFeePaise").value(0))
                .andExpect(jsonPath("$.bill.freeDelivery").value(true))
                .andExpect(jsonPath("$.bill.freeDeliveryShortfallPaise").value(0))
                .andExpect(jsonPath("$.bill.toPayPaise").value(19900 + 900))
                .andExpect(jsonPath("$.bill.mrpTotalPaise").value(24000 + 100))
                .andExpect(jsonPath("$.bill.savingsPaise").value(4200))
                .andExpect(jsonPath("$.itemCount").value(3));
    }

    @Test
    void unavailableLinesAreFlaggedAndExcludedFromTheBill() throws Exception {
        product("tomato", "Tomato", 3000, null, 50, true);
        product("apple", "Apple", 12000, null, 50, true);
        String token = startSession("tomato");
        mockMvc.perform(post("/api/cart/items").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content(addBody("apple", 1)));
        jdbc.update("UPDATE product SET active = false WHERE slug = 'apple'");

        mockMvc.perform(get("/api/cart").cookie(cookie(token)))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[1].available").value(false))
                .andExpect(jsonPath("$.lines[1].maxQuantity").value(0))
                .andExpect(jsonPath("$.lines[0].available").value(true))
                .andExpect(jsonPath("$.itemCount").value(1))
                .andExpect(jsonPath("$.bill.itemTotalPaise").value(3000));
    }

    private static JsonNode line(JsonNode cart, String slug) {
        for (JsonNode line : cart.get("lines")) {
            if (slug.equals(line.get("slug").asText())) {
                return line;
            }
        }
        throw new AssertionError("No line for " + slug + " in " + cart);
    }
}
