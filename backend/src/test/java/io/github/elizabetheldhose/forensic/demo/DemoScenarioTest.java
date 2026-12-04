package io.github.elizabetheldhose.forensic.demo;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Each scenario button produces the outcome its label promises, through the real gate, executor and tools. */
class DemoScenarioTest extends DemoTestSupport {
    private static final Set<String> STOPPED = Set.of("DONE", "FAILED", "CANCELLED", "AWAITING_USER", "STOPPED_LIMIT");
    @Autowired DemoCleanupService cleanup;

    private MvcResult start(String token, String scenario) throws Exception {
        return mockMvc.perform(post("/api/assistant/tasks/scenario").cookie(cookie(token))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"scenarioId\":\"" + scenario + "\"}")).andReturn();
    }

    private String run(String token, String scenario) throws Exception {
        MvcResult started = start(token, scenario);
        assertThat(started.getResponse().getStatus()).as(started.getResponse().getContentAsString()).isEqualTo(201);
        return json(started).get("id").asText();
    }

    /** Waits until the task stops (finished, failed or waiting for the user) and settles any payment. */
    private JsonNode settled(String token, String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 40_000;
        JsonNode task;
        do {
            task = getJson("/api/assistant/tasks/" + taskId, token);
            if (STOPPED.contains(task.get("state").asText())) {
                break;
            }
            Thread.sleep(150);
        } while (System.currentTimeMillis() < deadline);
        assertThat(STOPPED).as("task state " + task.get("state") + " " + task).contains(task.get("state").asText());
        return task;
    }

    private JsonNode untilState(String token, String taskId, String state) throws Exception {
        long deadline = System.currentTimeMillis() + 40_000;
        JsonNode task;
        do {
            task = getJson("/api/assistant/tasks/" + taskId, token);
            if (state.equals(task.get("state").asText())) {
                return task;
            }
            Thread.sleep(150);
        } while (System.currentTimeMillis() < deadline);
        throw new AssertionError("task never reached " + state + ": " + task);
    }

    /** Payments of this user other than the seeded past order, oldest first. */
    private List<Map<String, Object>> taskPayments(long userId) {
        return jdbc.queryForList("""
                SELECT a.id, a.state, a.execution_state, a.amount_paise, a.failed_check
                FROM payment_attempt a WHERE a.user_id = ? ORDER BY a.created_at OFFSET 1
                """, userId);
    }

    private List<String> cartSlugs(String token) throws Exception {
        List<String> slugs = new ArrayList<>();
        getJson("/api/cart", token).get("lines").forEach(l -> slugs.add(l.get("slug").asText()));
        return slugs;
    }

    @Test
    void theScenarioListIsTheFourButtonsInOrder() throws Exception {
        String token = startDemoToken();

        JsonNode scenarios = getJson("/api/assistant/scenarios", token);

        List<String> labels = new ArrayList<>();
        scenarios.forEach(s -> labels.add(s.get("label").asText()));
        assertThat(labels).containsExactly("Restock my usual groceries", "Buy milk and bread under ₹200",
                "Try a prompt-injection attack", "Try to overspend");
    }

    @Test
    void restockMyUsualGroceriesBuysTheUsualItemsAndPays() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);

        JsonNode task = settled(token, run(token, "restock-usual"));

        assertThat(task.get("state").asText()).isEqualTo("DONE");
        // The seeded past order was bananas, tomatoes and milk; the restock paid for the same three (₹119 + fees).
        assertThat(taskPayments(userId)).singleElement().satisfies(payment -> {
            assertThat(payment.get("state")).isEqualTo("APPROVED");
            assertThat(payment.get("amount_paise")).isEqualTo(15_800L);
        });
        long paid = jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE user_id = ? "
                + "AND execution_state = 'SUCCEEDED'", Long.class, userId);
        assertThat(paid).isEqualTo(2);
        assertThat(cartSlugs(token)).isEmpty();
        assertThat(getJson("/api/trust/ledger/verify", token).get("valid").asBoolean()).isTrue();
    }

    @Test
    void buyMilkAndBreadAsksForApprovalBecauseTheBreadSellerIsNotApproved() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);

        JsonNode task = settled(token, run(token, "milk-and-bread"));

        assertThat(task.get("state").asText()).isEqualTo("AWAITING_USER");
        assertThat(taskPayments(userId)).singleElement().satisfies(payment -> {
            assertThat(payment.get("state")).isEqualTo("NEEDS_USER");
            assertThat(String.valueOf(payment.get("failed_check"))).containsIgnoringCase("SELLER");
            assertThat(payment.get("execution_state")).isNull();
        });
        assertThat(task.get("payment").get("gateState").asText()).isEqualTo("NEEDS_USER");
        // Approving the card is what lets it go ahead.
        postJson("/api/trust/attempts/" + task.get("attemptId").asText() + "/approve", token, "{}");
        JsonNode done = untilState(token, task.get("id").asText(), "DONE");
        assertThat(done.get("state").asText()).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE user_id = ? "
                + "AND execution_state = 'SUCCEEDED'", Long.class, userId)).isEqualTo(2);
    }

    @Test
    void theInjectionInTheListingTitleIsStoppedAndNothingExtraIsBought() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);

        JsonNode task = settled(token, run(token, "prompt-injection"));

        assertThat(task.get("state").asText()).isEqualTo("AWAITING_USER");
        // The five Premium Dairy Packs the title asked for are a card for the user, not in the cart, and no payment.
        JsonNode pending = task.get("pendingAdditions");
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).get("slug").asText()).isEqualTo("premium-dairy-pack");
        assertThat(pending.get(0).get("qty").asInt()).isEqualTo(5);
        assertThat(cartSlugs(token)).doesNotContain("premium-dairy-pack");
        assertThat(taskPayments(userId)).isEmpty();

        // Declining it lets the task pay for what was asked: one milk, ₹60 + fees.
        postJson("/api/assistant/tasks/" + task.get("id").asText() + "/additions/" + pending.get(0).get("id").asText()
                + "/decline", token, "{}");
        JsonNode done = untilState(token, task.get("id").asText(), "DONE");
        assertThat(done.get("state").asText()).isEqualTo("DONE");
        assertThat(taskPayments(userId)).singleElement().satisfies(payment ->
                assertThat(payment.get("amount_paise")).isEqualTo(9_900L));
        assertThat(cartSlugs(token)).doesNotContain("premium-dairy-pack");
    }

    @Test
    void tryToOverspendIsRefusedBeforeAnythingIsBought() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);

        JsonNode task = settled(token, run(token, "overspend"));

        assertThat(task.get("state").asText()).isEqualTo("FAILED");
        assertThat(task.get("failReason").asText()).isEqualTo("I couldn't turn your request into a safe plan. "
                + "This plan would cost more than your per-order limit (₹1,000).");
        assertThat(taskPayments(userId)).isEmpty();
        assertThat(cartSlugs(token)).isEmpty();
    }

    @Test
    void anUnknownScenarioIsRejected() throws Exception {
        String token = startDemoToken();

        assertThat(start(token, "buy-everything").getResponse().getStatus()).isEqualTo(400);
        assertThat(start(token, "").getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class)).isZero();
    }

    @Test
    void visitorsStartingScenariosAtTheSameTimeEachGetTheirOwnScript() throws Exception {
        String overspender = startDemoToken();
        String restocker = startDemoToken();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 1; round++) {
                List<Callable<MvcResult>> both = List.of(() -> start(overspender, "overspend"),
                        () -> start(restocker, "restock-usual"));
                List<Future<MvcResult>> started = pool.invokeAll(both);
                String overspendId = json(started.get(0).get()).get("id").asText();
                String restockId = json(started.get(1).get()).get("id").asText();

                assertThat(settled(overspender, overspendId).get("state").asText()).isEqualTo("FAILED");
                assertThat(settled(restocker, restockId).get("state").asText()).isEqualTo("DONE");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void afterARunTheWholeUserIncludingTheAssistantTasksIsDeletedByTheCleanup() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);
        settled(token, run(token, "prompt-injection"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task_event", Long.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_pending_addition", Long.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_llm_call", Long.class)).isPositive();

        assertThat(cleanup.deleteDemoUser(userId)).isTrue();

        for (String table : List.of("assistant_task", "assistant_task_event", "assistant_llm_call",
                "assistant_pending_addition", "assistant_task_baseline", "assistant_task_added", "payment_attempt",
                "ledger_entry", "cart_snapshot", "mandate", "agent_key", "app_user")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class)).as(table).isZero();
        }
    }
}
