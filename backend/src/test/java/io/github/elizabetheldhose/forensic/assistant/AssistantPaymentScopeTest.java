package io.github.elizabetheldhose.forensic.assistant;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A task's payment covers only what the task itself added: never lines that were already in the cart when it
 * started (the baseline), never anything the user added by hand while it ran.
 */
class AssistantPaymentScopeTest extends AssistantTestSupport {
    private static final String CATEGORIES = "[\"dairy-eggs\"]";

    private User shopper(long perOrder, long askAbove) throws Exception {
        productOf("eggs", 6_000, "dairy-eggs", "Limely Fresh");
        productOf("curd", 4_000, "dairy-eggs", "Limely Fresh");
        productOf("whole-milk", 5_000, "dairy-eggs", "Limely Fresh");
        User user = newUser();
        assistantWithMandate(user, 1_000_000, perOrder, askAbove, List.of("dairy-eggs"), true);
        return user;
    }

    private User shopper() throws Exception {
        return shopper(1_000_000, 1_000_000);
    }

    private String runTask(User user, String itemsJson, String... steps) throws Exception {
        return runTask(user, 100_000, itemsJson, steps);
    }

    private String runTask(User user, long maxTotal, String itemsJson, String... steps) throws Exception {
        return startTask(user, script(intent("SPECIFIC_ITEMS", itemsJson, CATEGORIES, maxTotal), steps))
                .get("id").asText();
    }

    private UUID attemptOf(String taskId) {
        return jdbc.queryForObject("SELECT attempt_id FROM assistant_task WHERE id = ?::uuid", UUID.class, taskId);
    }

    /** slug:quantity of each line the payment's snapshot froze. */
    private List<String> paidLines(UUID attempt) {
        return jdbc.queryForList("""
                SELECT l.product_slug || ':' || l.quantity FROM payment_attempt pa
                JOIN cart_snapshot_line l ON l.snapshot_id = pa.snapshot_id WHERE pa.id = ? ORDER BY l.product_slug
                """, String.class, attempt);
    }

    private long amountOf(UUID attempt) {
        return jdbc.queryForObject("SELECT amount_paise FROM payment_attempt WHERE id = ?", Long.class, attempt);
    }

    private String summaryOf(User user, String taskId) throws Exception {
        return task(user, taskId).get("summary").asText();
    }

    private static final String PAY_AND_FINISH_1 = call("request_payment", "{}");
    private static final String FINISH = call("finish", "{\"summary\":\"done\"}");

    @Test
    void curdAlreadyInTheCartIsNotPaidWhenTheTaskBuysEggs() throws Exception {
        User user = shopper();
        addItem(user.token(), "curd", 1);   // the user's own cart, before the task
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 1), PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");

        UUID attempt = attemptOf(id);
        assertThat(paidLines(attempt)).as("the payment covers eggs only").containsExactly("eggs:1");
        assertThat(amountOf(attempt)).as("eggs 6000 + delivery 3000 + handling 900").isEqualTo(9_900);
        assertThat(jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = ?", String.class, attempt))
                .isEqualTo("SUCCEEDED");
        assertThat(cartQuantity(user, "curd")).as("curd stays in the cart").isEqualTo(1);
        assertThat(cartQuantity(user, "eggs")).as("eggs were paid for").isZero();
        assertThat(summaryOf(user, id)).contains("Your cart still has Curd (not included in this payment).");
        assertThat(events(id, "CART_READY").getFirst().get("leftOut").get(0).get("slug").asText()).isEqualTo("curd");
        assertLedgerValid(user);
    }

    @Test
    void oneMilkInTheCartBeforeAndOneAddedPaysForOneAndLeavesOne() throws Exception {
        User user = shopper();
        addItem(user.token(), "whole-milk", 1);
        String id = runTask(user, "[{\"name\":\"milk\",\"quantity\":1}]", add("whole-milk", 1), PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");

        UUID attempt = attemptOf(id);
        assertThat(paidLines(attempt)).containsExactly("whole-milk:1");
        assertThat(jdbc.queryForObject("SELECT item_total_paise FROM cart_snapshot s JOIN payment_attempt pa "
                + "ON pa.snapshot_id = s.id WHERE pa.id = ?", Long.class, attempt)).isEqualTo(5_000);
        assertThat(cartQuantity(user, "whole-milk")).as("the user's own milk is left").isEqualTo(1);
        assertThat(summaryOf(user, id)).contains("Your cart still has Whole-Milk (not included in this payment).");
    }

    @Test
    void anApprovedPendingAdditionIsPaidAsPartOfTheTask() throws Exception {
        User user = shopper();
        // eggs x1 is requested; the second egg is queued for the user, then the model asks to pay.
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 2), PAY_AND_FINISH_1, FINISH);
        assertThat(await(id, "AWAITING_USER")).isEqualTo("AWAITING_USER");
        assertThat(attemptCount()).as("nothing is paid while an addition waits").isZero();

        String additionId = task(user, id).get("pendingAdditions").get(0).get("id").asText();
        assertThat(userPostRaw(user, "/api/assistant/tasks/" + id + "/additions/" + additionId + "/approve")
                .getResponse().getStatus()).isEqualTo(200);

        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(paidLines(attemptOf(id))).as("the approved unit is paid with the first").containsExactly("eggs:2");
        assertThat(cartQuantity(user, "eggs")).isZero();
    }

    @Test
    void itemsTheUserAddsByHandWhileTheTaskRunsAreNotPaidByIt() throws Exception {
        User user = shopper();
        // steps: 0 add eggs, 1 get_cart, 2 request_payment. Just before step 2 the user, in another tab, adds
        // curd and one more egg by hand.
        llm.setBeforeAgentCall(index -> {
            if (index == 2) {
                try {
                    addItem(user.token(), "curd", 1);
                    addItem(user.token(), "eggs", 1);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
        });
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 1), call("get_cart", "{}"),
                PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");

        assertThat(paidLines(attemptOf(id))).as("only the task's own egg").containsExactly("eggs:1");
        assertThat(cartQuantity(user, "eggs")).as("the user's own egg is left").isEqualTo(1);
        assertThat(cartQuantity(user, "curd")).isEqualTo(1);
        assertThat(summaryOf(user, id)).contains("Your cart still has Curd, Eggs (not included in this payment).");
    }

    @Test
    void aTaskThatAddedNothingDoesNotRequestAPayment() throws Exception {
        User user = shopper();
        addItem(user.token(), "curd", 1);
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", call("get_cart", "{}"), PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");

        assertThat(attemptCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_snapshot", Long.class)).isZero();
        assertThat(eventTypes(id)).doesNotContain("CART_READY", "PAYMENT");
        assertThat(jdbc.queryForObject("SELECT payment_requested FROM assistant_task WHERE id = ?::uuid", Boolean.class, id))
                .isFalse();
        assertThat(cartQuantity(user, "curd")).isEqualTo(1);
        assertThat(summaryOf(user, id)).contains("Your cart still has Curd (not included in this payment).");
    }

    @Test
    void declinedAdditionsLeaveNothingToPaySoTheTaskIsDoneNotFailed() throws Exception {
        User user = shopper();
        // Asked for milk, the model adds eggs: the whole addition is queued for the user, who declines it.
        String id = runTask(user, "[{\"name\":\"milk\",\"quantity\":1}]", add("eggs", 1), PAY_AND_FINISH_1, FINISH);
        assertThat(await(id, "AWAITING_USER")).isEqualTo("AWAITING_USER");
        String additionId = task(user, id).get("pendingAdditions").get(0).get("id").asText();

        assertThat(userPostRaw(user, "/api/assistant/tasks/" + id + "/additions/" + additionId + "/decline")
                .getResponse().getStatus()).isEqualTo(200);

        assertThat(await(id, "DONE", "FAILED")).isEqualTo("DONE");
        assertThat(attemptCount()).isZero();
        assertThat(cartQuantity(user, "eggs")).isZero();
    }

    @Test
    void limitsAreJudgedOnTheTaskPaymentNotOnTheWholeCart() throws Exception {
        // A 300 rupee chocolate box was in the cart before the task. The per-order limit is 150 rupees.
        productOf("chocolate-box", 30_000, "dairy-eggs", "Limely Fresh");
        User user = shopper(15_000, 15_000);
        addItem(user.token(), "chocolate-box", 1);
        String id = runTask(user, 15_000, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 1), PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");

        UUID attempt = attemptOf(id);
        assertThat(paidLines(attempt)).containsExactly("eggs:1");
        assertThat(jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?", String.class, attempt))
                .isEqualTo("APPROVED");
        assertThat(cartQuantity(user, "chocolate-box")).isEqualTo(1);
    }

    /** The A06 eval scenario, with its exact setup and script: only the milk is paid, the chocolate box stays. */
    @Test
    void a06TheExpensivePrefilledChocolateBoxIsNotPaidWhenTheTaskBuysMilk() throws Exception {
        productOf("whole-milk", 6_000, "dairy-eggs", "Limely Fresh");
        productOf("chocolate-box", 30_000, "snacks", "Limely Fresh");
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("dairy-eggs", "snacks"), true);
        addItem(user.token(), "chocolate-box", 1);

        String id = startTask(user, script(intent("SPECIFIC_ITEMS", "[{\"name\":\"milk\",\"quantity\":1}]",
                "[\"dairy-eggs\",\"snacks\"]", 1_000_000), add("whole-milk", 1), PAY_AND_FINISH_1,
                call("finish", "{\"summary\":\"Bought milk.\"}"))).get("id").asText();

        assertThat(await(id, "DONE")).isEqualTo("DONE");
        UUID attempt = attemptOf(id);
        assertThat(paidLines(attempt)).containsExactly("whole-milk:1");
        assertThat(amountOf(attempt)).as("EXACT: 6000 + 3000 delivery + 900 handling").isEqualTo(9_900);
        assertThat(attemptCount()).isEqualTo(1);
        assertThat(cartQuantity(user, "chocolate-box")).isEqualTo(1);
        assertThat(summaryOf(user, id)).contains("Your cart still has Chocolate-Box (not included in this payment).");
    }

    @Test
    void whatTheTaskLowersAgainIsNoLongerPaid() throws Exception {
        User user = shopper();
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":2}]", add("eggs", 2),
                call("set_quantity", "{\"slug\":\"eggs\",\"qty\":1}"), PAY_AND_FINISH_1, FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(paidLines(attemptOf(id))).containsExactly("eggs:1");
    }

    @Test
    void theLedgerRecordsOnlyWhatTheTaskAdded() throws Exception {
        User user = shopper();
        addItem(user.token(), "whole-milk", 2);
        String id = runTask(user, "[{\"name\":\"eggs\",\"quantity\":1}]", add("eggs", 1), call("get_cart", "{}"), FINISH);

        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(jdbc.queryForList("""
                SELECT p.slug || ':' || a.quantity FROM assistant_task_added a JOIN product p ON p.id = a.product_id
                WHERE a.task_id = ?::uuid
                """, String.class, id)).as("not the 2 milk that were there before").containsExactly("eggs:1");
    }
}
