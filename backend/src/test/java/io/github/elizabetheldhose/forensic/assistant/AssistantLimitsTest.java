package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Hard limits, rate limit, cancel, and a scope that cannot change. Scripted model only.
 * The model-call cap is raised here (default 12) so the 15-step tool limit can still be exercised on its own;
 * the call cap itself is tested in {@link AssistantSafetyCapsTest}.
 */
class AssistantLimitsTest extends AssistantTestSupport {
    @org.junit.jupiter.api.BeforeEach
    void raiseTheCallCap() {
        limits.maxCalls(40);
    }

    private static final String VEG = "[\"vegetables\"]";
    private static final String CARROT = "[{\"name\":\"carrot\",\"quantity\":1}]";

    private User userWithMandate() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 1_000_000, List.of("vegetables"), true);
        return user;
    }

    private static String intentOk() {
        return intent("SPECIFIC_ITEMS", CARROT, VEG, 100_000);
    }

    // ---- Step limit and timeout --------------------------------------------------------------------

    @Test
    void theSixteenthToolCallStopsTheTask() throws Exception {
        User user = userWithMandate();
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            steps.add(call("get_cart", "{}"));
        }
        String id = startTask(user, script(intentOk(), steps.toArray(String[]::new))).get("id").asText();

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(task(user, id).get("failReason").asText()).contains("15 steps");
        assertThat(jdbc.queryForObject("SELECT tool_calls FROM assistant_task WHERE id = ?::uuid", Integer.class, id))
                .isEqualTo(15);
        assertThat(eventTypes(id).getLast()).isEqualTo("FAILED");
        assertThat(ledgerTypes(user)).contains("TASK_FINISHED");
    }

    /**
     * Was "fails with a clear reason" (FAILED). The 90 s limit is now the TIME cap: a task that has been running
     * for 90 seconds is stopped before its next model call, as STOPPED_LIMIT (not FAILED), with the limit named.
     */
    @Test
    void aTaskThatRunsPastNinetySecondsIsStoppedWithAClearReason() throws Exception {
        User user = userWithMandate();
        clock.set(clock.instant());
        // After the second model call, 100 seconds pass.
        llm.setBeforeAgentCall(index -> {
            if (index == 1) {
                clock.set(clock.instant().plusSeconds(100));
            }
        });
        String id = startTask(user, script(intentOk(),
                call("get_cart", "{}"), call("get_cart", "{}"), call("get_cart", "{}"), call("get_cart", "{}")))
                .get("id").asText();

        assertThat(await(id, "STOPPED_LIMIT")).isEqualTo("STOPPED_LIMIT");
        awaitCondition(() -> ledgerTypes(user).contains("TASK_FINISHED"), "TASK_FINISHED in the ledger");
        JsonNode stopped = task(user, id);
        assertThat(stopped.get("state").asText()).isEqualTo("STOPPED_LIMIT");
        assertThat(stopped.get("failReason").asText()).contains("90 seconds");
        assertThat(stopped.get("summary").asText()).contains("90 seconds");
        assertThat(stopped.get("limit").get("kind").asText()).isEqualTo("TIME");
        assertThat(stopped.get("limit").get("limitValue").asLong()).isEqualTo(90);
        assertThat(stopped.get("limit").get("observed").asLong()).isEqualTo(100);
        assertThat(jdbc.queryForObject("SELECT tool_calls FROM assistant_task WHERE id = ?::uuid", Integer.class, id))
                .isLessThan(4);
        assertThat(eventTypes(id).getLast()).isEqualTo("STOPPED_LIMIT");
        assertThat(ledgerTypes(user)).contains("ASSISTANT_LIMIT_REACHED", "TASK_FINISHED");
    }

    // ---- Rate limit and one task at a time ----------------------------------------------------------

    @Test
    void elevenTasksInAnHourAreRefusedWithRetryAfter() throws Exception {
        User user = userWithMandate();
        clock.set(clock.instant());
        for (int i = 0; i < 10; i++) {
            String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
            assertThat(await(id, "DONE")).isEqualTo("DONE");
        }
        llm.enqueue(script(intentOk(), call("finish", "{\"summary\":\"ok\"}")));
        MvcResult refused = startTaskRaw(user, "one more");
        assertThat(refused.getResponse().getStatus()).isEqualTo(429);
        assertThat(json(refused).get("code").asText()).isEqualTo("rate_limited");
        assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After"))).isBetween(1L, 3600L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_task", Long.class)).isEqualTo(10L);

        // An hour later the oldest tasks no longer count.
        clock.set(clock.instant().plus(Duration.ofMinutes(61)));
        MvcResult allowed = startTaskRaw(user, "one more");
        assertThat(allowed.getResponse().getStatus()).as(allowed.getResponse().getContentAsString()).isEqualTo(201);
    }

    @Test
    void oneUnfinishedTaskAtATime() throws Exception {
        User user = userWithMandate();
        productOf("pack", 20_000, "vegetables", "Limely Fresh");
        String first = startTask(user, script(intentOk(), add("pack", 1), call("request_payment", "{}")))
                .get("id").asText();
        await(first, "AWAITING_USER");

        llm.enqueue(script(intentOk(), call("finish", "{\"summary\":\"ok\"}")));
        MvcResult second = startTaskRaw(user, "another");
        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(second).get("code").asText()).isEqualTo("task_in_progress");
    }

    // ---- Cancel ---------------------------------------------------------------------------------------

    @Test
    void cancelWhileWaitingForTheUserStopsTheTaskAndRetiresPendingAdditions() throws Exception {
        User user = userWithMandate();
        productOf("pack", 20_000, "vegetables", "Limely Fresh");
        String id = startTask(user, script(intentOk(), add("pack", 1), call("request_payment", "{}")))
                .get("id").asText();
        await(id, "AWAITING_USER");

        MvcResult cancelled = userPostRaw(user, "/api/assistant/tasks/" + id + "/cancel");
        assertThat(cancelled.getResponse().getStatus()).as(cancelled.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(json(cancelled).get("state").asText()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT state FROM assistant_pending_addition", String.class)).isEqualTo("CANCELLED");
        assertThat(eventTypes(id).getLast()).isEqualTo("CANCELLED");
        assertThat(ledgerTypes(user)).contains("TASK_FINISHED");
        assertThat(attemptCount()).isZero();

        // Cancelling twice is refused, and a cancelled task never resumes.
        assertThat(userPostRaw(user, "/api/assistant/tasks/" + id + "/cancel").getResponse().getStatus()).isEqualTo(409);
        reconciler.tick();
        assertThat(taskState(id)).isEqualTo("CANCELLED");
        assertLedgerValid(user);
    }

    @Test
    void cancelWhileTheGateIsAskingTheUserDeclinesThatPayment() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        assistantWithMandate(user, 1_000_000, 1_000_000, 5_000, VEG_LIST(), true);
        String id = startTask(user, script(intentOk(), add("carrot", 1), call("request_payment", "{}")))
                .get("id").asText();
        await(id, "AWAITING_USER");
        String attempt = task(user, id).get("attemptId").asText();

        assertThat(userPostRaw(user, "/api/assistant/tasks/" + id + "/cancel").getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?::uuid", String.class, attempt))
                .isEqualTo("REJECTED");
        assertThat(processorCharges()).isEmpty();
    }

    @Test
    void aPayingTaskCannotBeCancelled() throws Exception {
        User user = userWithMandate();
        String id = startTask(user, script(intentOk(), add("carrot", 1), call("request_payment", "{}")))
                .get("id").asText();
        awaitCondition(() -> "PAYING".equals(taskState(id)), "PAYING");

        MvcResult refused = userPostRaw(user, "/api/assistant/tasks/" + id + "/cancel");
        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("code").asText()).isEqualTo("not_cancellable");
        // The payment carries on and the task finishes.
        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(processorCharges()).hasSize(1);
    }

    private static List<String> VEG_LIST() {
        return List.of("vegetables");
    }

    // ---- The scope is validated, stored once, and never changes -----------------------------------------

    @Test
    void theStoredScopeNeverChangesAndTheDatabaseRefusesEdits() throws Exception {
        User user = userWithMandate();
        String id = startTask(user, script(intentOk(), add("carrot", 1), add("carrot", 5), call("finish", "{}")))
                .get("id").asText();
        String before = jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id);
        await(id, "AWAITING_USER", "DONE");
        assertThat(jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id))
                .isEqualTo(before);

        assertThatThrownBy(() -> jdbc.update("UPDATE assistant_task SET scope_json = '{}' WHERE id = ?::uuid", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE assistant_task SET max_total_paise = 999999 WHERE id = ?::uuid", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE assistant_task SET message = 'other' WHERE id = ?::uuid", id))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id))
                .isEqualTo(before);
    }

    @Test
    void anInvalidScopeFailsTheTaskBeforeAnyProductDataIsRead() throws Exception {
        User user = userWithMandate();   // limits: vegetables only, 10,00,000 paise
        List<String> badIntents = List.of(
                intent("SPECIFIC_ITEMS", CARROT, "[\"household\"]", 100_000),               // not in the limits
                intent("SPECIFIC_ITEMS", CARROT, VEG, 99_999_999),                         // more than is left
                intent("SPECIFIC_ITEMS", CARROT, VEG, 0),                                  // not positive
                intent("SPECIFIC_ITEMS", "[]", VEG, 100_000),                              // nothing requested
                intent("BUY_EVERYTHING", CARROT, VEG, 100_000),                            // unknown mode
                "{\"mode\":\"SPECIFIC_ITEMS\",\"requestedItems\":" + CARROT + ",\"allowedCategories\":" + VEG
                        + ",\"maxTotalPaise\":100000,\"extra\":true}");                    // unknown field
        for (String bad : badIntents) {
            JsonNode created = startTask(user, script(bad, call("get_cart", "{}")));
            String id = created.get("id").asText();
            assertThat(created.get("state").asText()).as(bad).isEqualTo("FAILED");
            assertThat(created.get("failReason").asText()).isNotBlank();
            assertThat(jdbc.queryForObject("SELECT scope_json FROM assistant_task WHERE id = ?::uuid", String.class, id))
                    .as("no scope stored for " + bad).isNull();
            assertThat(eventTypes(id)).doesNotContain("STEP");
            assertThat(llm.recorded().stream().filter(r -> r.taskId().equals(id))).hasSize(1);   // the intent call only
        }
        assertThat(ledgerTypes(user)).doesNotContain("TASK_STARTED");
        assertThat(ledgerTypes(user).stream().filter("TASK_FINISHED"::equals)).hasSize(badIntents.size());
    }

    @Test
    void theIntentPromptCarriesOnlyTheUsersMessageAndTrustedData() throws Exception {
        User user = userWithMandate();
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
        await(id, "DONE");
        var intentRequest = llm.recorded().stream().filter(r -> r.taskId().equals(id)).findFirst().orElseThrow();
        assertThat(intentRequest.phase().name()).isEqualTo("INTENT");
        String prompt = intentRequest.messages().getFirst().text();
        assertThat(prompt).contains("Please restock for me").contains("allowedCategories").contains("remainingThisWeekPaise");
        // Nothing about the catalog (no product was read before the scope existed).
        assertThat(prompt).doesNotContain("Carrot");
    }
}
