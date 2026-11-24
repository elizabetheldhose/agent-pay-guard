package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a paid order leaves behind for the next request: nothing. A later task starts from a cart without the earlier
 * order's items, and its payment covers only what it added itself.
 */
class AssistantPaidCartTest extends AssistantTestSupport {
    private static final String CATEGORIES = "[\"dairy-eggs\",\"bakery\"]";

    private User shopper() throws Exception {
        productOf("whole-milk", 5_000, "dairy-eggs", "Limely Fresh");
        productOf("whole-wheat-bread", 4_000, "bakery", "Limely Fresh");
        productOf("eggs", 6_000, "dairy-eggs", "Limely Fresh");
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("dairy-eggs", "bakery"), true);
        return user;
    }

    private String runPaidTask(User user, String itemsJson, String... steps) throws Exception {
        String[] all = new String[steps.length + 2];
        System.arraycopy(steps, 0, all, 0, steps.length);
        all[steps.length] = call("request_payment", "{}");
        all[steps.length + 1] = call("finish", "{\"summary\":\"done\"}");
        String id = startTask(user, script(intent("SPECIFIC_ITEMS", itemsJson, CATEGORIES, 100_000), all))
                .get("id").asText();
        assertThat(await(id, "DONE")).isEqualTo("DONE");
        return id;
    }

    private UUID attemptOf(String taskId) {
        return jdbc.queryForObject("SELECT attempt_id FROM assistant_task WHERE id = ?::uuid", UUID.class, taskId);
    }

    private List<String> snapshotSlugs(UUID attempt) {
        return jdbc.queryForList("""
                SELECT l.product_slug FROM payment_attempt pa JOIN cart_snapshot_line l ON l.snapshot_id = pa.snapshot_id
                WHERE pa.id = ? ORDER BY l.product_slug
                """, String.class, attempt);
    }

    @Test
    void afterPayingForMilkAndBreadANewTaskForEggsStartsFromAnEmptyCartAndPaysForEggsOnly() throws Exception {
        User user = shopper();
        String first = runPaidTask(user, "[{\"name\":\"milk\",\"quantity\":1},{\"name\":\"bread\",\"quantity\":1}]",
                add("whole-milk", 1), add("whole-wheat-bread", 1));
        assertThat(snapshotSlugs(attemptOf(first))).containsExactly("whole-milk", "whole-wheat-bread");
        assertThat(cartQuantity(user, "whole-milk")).as("paid for, so out of the cart").isZero();
        assertThat(cartQuantity(user, "whole-wheat-bread")).isZero();

        String second = runPaidTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 1));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task_baseline WHERE task_id = ?::uuid",
                Long.class, second)).as("the new baseline has no milk and no bread").isZero();
        UUID attempt = attemptOf(second);
        assertThat(snapshotSlugs(attempt)).as("the payment covers eggs only").containsExactly("eggs");
        long eggsTotal = jdbc.queryForObject("""
                SELECT s.total_paise FROM payment_attempt pa JOIN cart_snapshot s ON s.id = pa.snapshot_id
                WHERE pa.id = ?
                """, Long.class, attempt);
        assertThat(jdbc.queryForObject("SELECT amount_paise FROM payment_attempt WHERE id = ?", Long.class, attempt))
                .isEqualTo(eggsTotal);
        assertThat(jdbc.queryForObject("SELECT item_total_paise FROM cart_snapshot s JOIN payment_attempt pa "
                + "ON pa.snapshot_id = s.id WHERE pa.id = ?", Long.class, attempt)).isEqualTo(6_000);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_item", Long.class)).isZero();
        assertLedgerValid(user);
    }

    @Test
    void buyingMilkAgainInALaterOrderIsAllowed() throws Exception {
        User user = shopper();
        runPaidTask(user, "[{\"name\":\"milk\",\"quantity\":1}]", add("whole-milk", 1));

        String again = runPaidTask(user, "[{\"name\":\"milk\",\"quantity\":1}]", add("whole-milk", 1));

        assertThat(snapshotSlugs(attemptOf(again))).containsExactly("whole-milk");
        assertThat(jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = ?", String.class,
                attemptOf(again))).isEqualTo("SUCCEEDED");
        JsonNode ledger = objectMapper.readTree(jdbc.queryForObject(
                "SELECT payload_json FROM ledger_entry WHERE user_id = ? AND type = 'PAYMENT_CART_CLEARED' "
                        + "ORDER BY seq DESC LIMIT 1", String.class, user.id()));
        assertThat(ledger.get("lines").get(0).get("removedQty").asInt()).isEqualTo(1);
    }
}
