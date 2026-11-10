package io.github.elizabetheldhose.forensic.cart;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency over real HTTP. The per-line cap is raised to 50 here so that 20 parallel
 * increments can prove that no update is lost (the default cap of 10 would hide that; the cap
 * itself is covered in {@link CartIntegrationTest}).
 */
@TestPropertySource(properties = "limely.cart.max-quantity-per-line=50")
class CartConcurrencyTest extends CartTestSupport {

    @Test
    void twentyParallelIncrementsOnOneProductEndAtTwenty() throws Exception {
        product("banana", "Banana", 5000, null, 100, true);
        product("tomato", "Tomato", 3000, null, 100, true);
        String token = startSession("banana"); // version 1

        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> httpPost(token, addBody("tomato", 1)).statusCode());
        }
        assertThat(runConcurrently(tasks)).containsOnly(200);

        JsonNode cart = objectMapper.readTree(httpGet(token).body());
        assertThat(quantityOf(cart, "tomato")).isEqualTo(20);
        assertThat(cart.get("version").asLong()).isEqualTo(21);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_item", Long.class)).isEqualTo(2);
    }

    /**
     * Increments and set-quantity calls race on the same cart and the same lines. Every write
     * locks the cart row before cart_item, so none may fail with a deadlock (which would surface
     * as a 500). Set-quantity calls may lose the optimistic-lock race (409), and the final version
     * must equal 1 + the number of successful writes.
     */
    @RepeatedTest(3)
    void parallelIncrementsAndSetQuantityFinishWithoutDeadlock() throws Exception {
        product("apple", "Apple", 12000, null, 100, true);
        product("pear", "Pear", 9000, null, 100, true);
        String token = startSession("apple"); // version 1
        assertThat(httpPost(token, addBody("pear", 1)).statusCode()).isEqualTo(200); // version 2

        List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String slug = i % 2 == 0 ? "apple" : "pear";
            int quantity = 1 + (i % 7);
            if (i % 4 < 2) {
                tasks.add(() -> httpPost(token, addBody(slug, 1)));
            } else {
                tasks.add(() -> {
                    long version = objectMapper.readTree(httpGet(token).body()).get("version").asLong();
                    return httpPatch(token, slug, setBody(quantity, version));
                });
            }
        }
        List<HttpResponse<String>> responses = runConcurrently(tasks);

        long ok = 0;
        for (HttpResponse<String> response : responses) {
            assertThat(response.statusCode()).as(response.body()).isIn(200, 409);
            if (response.statusCode() == 409) {
                // Only genuine optimistic-lock conflicts, never the constraint safety net.
                assertThat(objectMapper.readTree(response.body()).has("currentVersion")).isTrue();
            } else {
                ok++;
            }
        }
        assertThat(ok).isGreaterThanOrEqualTo(20); // all increments succeed

        JsonNode cart = objectMapper.readTree(httpGet(token).body());
        assertThat(cart.get("version").asLong()).isEqualTo(2 + ok);
        assertThat(quantityOf(cart, "apple")).isBetween(1, 50);
        assertThat(quantityOf(cart, "pear")).isBetween(1, 50);
    }

    private static int quantityOf(JsonNode cart, String slug) {
        for (JsonNode line : cart.get("lines")) {
            if (slug.equals(line.get("slug").asText())) {
                return line.get("quantity").asInt();
            }
        }
        throw new AssertionError("No line for " + slug + " in " + cart);
    }
}
