package io.github.elizabetheldhose.forensic.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariDataSource;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmThrottledException;
import io.github.elizabetheldhose.forensic.assistant.task.LimitReachedException;
import io.github.elizabetheldhose.forensic.assistant.task.LimitReachedException.Limit;
import io.github.elizabetheldhose.forensic.assistant.task.MeteredLlm;
import io.github.elizabetheldhose.forensic.assistant.task.TaskLifecycle;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The per-task caps (calls, time, payments), the daily budget, retries on throttling and the active-time
 * tracking, with the default limits: 12 calls, 90 s, 1 payment request, $2 a day (IST). Scripted model only.
 */
class AssistantSafetyCapsTest extends AssistantCapsTestBase {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired TaskLifecycle lifecycle;
    @Autowired MeteredLlm metered;
    @Autowired DataSource dataSource;

    // ---- Call cap -------------------------------------------------------------------------------------

    @Test
    void theCallCapStopsTheTaskBeforeTheThirteenthModelCall() throws Exception {
        User user = userWithMandate();
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            steps.add(call("get_cart", "{}"));
        }
        String id = startTask(user, script(intentOk(), steps.toArray(String[]::new))).get("id").asText();

        assertThat(await(id, "STOPPED_LIMIT")).isEqualTo("STOPPED_LIMIT");
        awaitFinishedInLedger(user);
        Map<String, Object> task = row(id);
        // The intent step is call 1, so the agent made 11 calls; the 13th never happened.
        assertThat(number(task, "model_calls")).isEqualTo(12);
        assertThat(llmCallRows(id)).isEqualTo(12);
        assertThat(number(task, "tool_calls")).isEqualTo(11);
        assertThat(task.get("limit_kind")).isEqualTo("CALLS");
        assertThat(number(task, "limit_value")).isEqualTo(12);
        assertThat(number(task, "limit_observed")).isEqualTo(12);

        JsonNode dto = task(user, id);
        assertThat(dto.get("state").asText()).isEqualTo("STOPPED_LIMIT");
        assertThat(dto.get("limit").get("kind").asText()).isEqualTo("CALLS");
        assertThat(dto.get("summary").asText()).startsWith("I stopped:").contains("12 model steps");

        assertThat(eventTypes(id).getLast()).isEqualTo("STOPPED_LIMIT");
        JsonNode event = events(id, "STOPPED_LIMIT").getFirst();
        assertThat(event.get("limit").get("limit").asText()).isEqualTo("CALLS");

        // The ledger names the limit, its value and what was observed, then records the task's end.
        JsonNode entry = ledgerPayload(user, "ASSISTANT_LIMIT_REACHED");
        assertThat(entry.get("taskId").asText()).isEqualTo(id);
        assertThat(entry.get("limit").asText()).isEqualTo("CALLS");
        assertThat(entry.get("limitValue").asLong()).isEqualTo(12);
        assertThat(entry.get("observed").asLong()).isEqualTo(12);
        assertThat(entry.get("unit").asText()).isEqualTo("calls");
        List<String> types = ledgerTypes(user);
        assertThat(types.indexOf("ASSISTANT_LIMIT_REACHED")).isLessThan(types.indexOf("TASK_FINISHED"));
        assertThat(ledgerPayload(user, "TASK_FINISHED").get("state").asText()).isEqualTo("STOPPED_LIMIT");
        // The hash chain still verifies with the new entry types in it.
        assertLedgerValid(user);
    }

    // ---- Payment cap ------------------------------------------------------------------------------------

    @Test
    void aSecondPaymentRequestStopsTheTaskEvenAfterTheFirstWasBlocked() throws Exception {
        User user = userWithMandate();
        // A 1 paise ceiling: the first request is blocked by the scope (it is still a request and counts).
        String id = startTask(user, script(intent("SPECIFIC_ITEMS", CARROT, VEG, 1),
                add("carrot", 1), call("request_payment", "{}"), call("request_payment", "{}"),
                call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();

        assertThat(await(id, "STOPPED_LIMIT", "DONE", "FAILED")).isEqualTo("STOPPED_LIMIT");
        awaitFinishedInLedger(user);
        Map<String, Object> task = row(id);
        assertThat(task.get("limit_kind")).isEqualTo("PAYMENTS");
        assertThat(number(task, "limit_value")).isEqualTo(1);
        assertThat(number(task, "limit_observed")).isEqualTo(1);
        assertThat(number(task, "payment_requests")).isEqualTo(1);
        // Nothing was ever sent for payment.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_attempt", Long.class)).isZero();
        assertThat(ledgerPayload(user, "ASSISTANT_LIMIT_REACHED").get("limit").asText()).isEqualTo("PAYMENTS");
        assertLedgerValid(user);
    }

    @Test
    void aPaymentAskedForAfterThePendingAdditionsWereDecidedIsNotCountedTwice() throws Exception {
        User user = userWithMandate();
        String id = pausedTask(user, clock.instant());
        // The model's request counted once, when it made it.
        assertThat(number(row(id), "payment_requests")).isEqualTo(1);

        JsonNode waiting = task(user, id);
        String additionId = waiting.get("pendingAdditions").get(0).get("id").asText();
        userPost(user, "/api/assistant/tasks/" + id + "/additions/" + additionId + "/approve", 200);
        awaitCondition(() -> jdbc.queryForObject("SELECT count(*) FROM payment_attempt", Long.class) > 0,
                "the payment to be sent after the decision");
        String state = await(id, "DONE", "AWAITING_USER", "STOPPED_LIMIT", "FAILED");

        // Sent in code after the user's decision: not a second model request, so the cap did not stop it.
        assertThat(state).isNotEqualTo("STOPPED_LIMIT");
        assertThat(number(row(id), "payment_requests")).isEqualTo(1);
    }

    // ---- A waiting payment request survives a stop ---------------------------------------------------------

    @Test
    void aPaymentWaitingForTheUserSurvivesAStopAndCanStillBeApproved() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        User user = newUser();
        // askAbove below the cart total: the gate asks the user.
        assistantWithMandate(user, 500_000, 500_000, 5_000, List.of("vegetables"), true);
        String id = startTask(user, script(intent("SPECIFIC_ITEMS", CARROT, VEG, 50_000),
                add("carrot", 1), call("request_payment", "{}"), call("finish", "{\"summary\":\"done\"}")))
                .get("id").asText();
        assertThat(await(id, "AWAITING_USER")).isEqualTo("AWAITING_USER");
        String attemptId = task(user, id).get("attemptId").asText();
        assertThat(attemptState(attemptId)).isEqualTo("NEEDS_USER");

        // What a cap does when it fires (a model call is never made while waiting, so this is the stop path itself).
        assertThat(lifecycle.stopLimit(uuid(id), new LimitReachedException(Limit.DAILY_BUDGET, 2_000_000, 2_000_100)))
                .isTrue();
        assertThat(taskState(id)).isEqualTo("STOPPED_LIMIT");
        // The request is left alone for the user: still NEEDS_USER, nothing declined.
        assertThat(attemptState(attemptId)).isEqualTo("NEEDS_USER");
        reconciler.tick();
        assertThat(taskState(id)).isEqualTo("STOPPED_LIMIT");

        // Approving is a human action: it works, executes, and is not counted as a model payment request.
        userPost(user, "/api/trust/attempts/" + attemptId + "/approve", 200);
        awaitCondition(() -> {
            paymentExecutor.pollOnce();
            return processorCharges().size() == 1 && "SUCCEEDED".equals(processorCharges().getFirst().status());
        }, "the approved payment to execute");
        assertThat(attemptState(attemptId)).isEqualTo("APPROVED");
        assertThat(taskState(id)).isEqualTo("STOPPED_LIMIT");
        assertThat(number(row(id), "payment_requests")).isEqualTo(1);
        assertThat(task(user, id).get("summary").asText()).contains("Paid");
        assertLedgerValid(user);
    }

    @Test
    void pendingAdditionsAreCancelledWhenATaskIsStopped() throws Exception {
        User user = userWithMandate();
        String id = pausedTask(user, clock.instant());
        assertThat(lifecycle.stopLimit(uuid(id), new LimitReachedException(Limit.TIME, 90, 95))).isTrue();
        assertThat(jdbc.queryForObject("SELECT state FROM assistant_pending_addition", String.class))
                .isEqualTo("CANCELLED");
    }

    // ---- Daily budget ---------------------------------------------------------------------------------------

    @Test
    void dailyBudgetCountsAppCallsIgnoresEvalAndStopsBeforeTheModelIsCalled() throws Exception {
        User user = userWithMandate();
        String first = finishedTask(user);
        Instant now = clock.instant();

        // Evaluation spend is not counted, however large.
        insertCall(first, "EVAL", 5_000_000, now);
        String second = finishedTask(user);
        assertThat(taskState(second)).isEqualTo("DONE");

        // $2 of APP spend today: the next task is stopped at its very first model call.
        insertCall(first, "APP", 2_000_000, now);
        llm.reset();
        JsonNode created = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}")));
        String third = created.get("id").asText();
        assertThat(created.get("state").asText()).isEqualTo("STOPPED_LIMIT");
        assertThat(created.get("limit").get("kind").asText()).isEqualTo("DAILY_BUDGET");
        assertThat(created.get("limit").get("limitValue").asLong()).isEqualTo(2_000_000);
        assertThat(created.get("limit").get("observed").asLong()).isGreaterThanOrEqualTo(2_000_000);
        assertThat(created.get("limit").get("unit").asText()).isEqualTo("micro_usd");
        assertThat(llm.recorded()).as("no model call was made").isEmpty();
        assertThat(llmCallRows(third)).isZero();
        assertThat(ledgerPayload(user, "ASSISTANT_LIMIT_REACHED").get("limit").asText()).isEqualTo("DAILY_BUDGET");
        llm.reset();
        assertLedgerValid(user);
    }

    @Test
    void dailyBudgetResetsAtMidnightInIndia() throws Exception {
        User user = userWithMandate();
        String first = finishedTask(user);
        // The next midnight in Asia/Kolkata (within the next 24 hours).
        Instant midnight = LocalDate.now(IST).plusDays(1).atStartOfDay(IST).toInstant();
        insertCall(first, "APP", 2_000_000, midnight.minus(Duration.ofHours(1)));

        clock.set(midnight.minusSeconds(1));
        JsonNode before = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}")));
        assertThat(before.get("state").asText()).isEqualTo("STOPPED_LIMIT");
        assertThat(before.get("limit").get("kind").asText()).isEqualTo("DAILY_BUDGET");
        llm.reset();

        clock.set(midnight);
        String after = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
        assertThat(await(after, "DONE")).isEqualTo("DONE");
    }

    // ---- Retries on throttling ------------------------------------------------------------------------------

    @Test
    void aThrottledCallIsRetriedAndCountsAsOneCall() throws Exception {
        User user = userWithMandate();
        Instant start = clock.instant();
        clock.set(start);
        AtomicInteger attempts = new AtomicInteger();
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT && attempts.incrementAndGet() <= 2) {
                throw new LlmThrottledException("429", null);
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();

        assertThat(await(id, "DONE")).isEqualTo("DONE");
        assertThat(attempts.get()).as("two throttled attempts and the one that answered").isEqualTo(3);
        // One intent call and one agent call: the throttled attempts did not count and were not logged.
        assertThat(number(row(id), "model_calls")).isEqualTo(2);
        assertThat(llmCallRows(id)).isEqualTo(2);
        // Exponential backoff with jitter: 0.25 to 0.5 s, then 0.5 to 1 s.
        List<Duration> waits = sleeper.waits();
        assertThat(waits).hasSize(2);
        assertThat(waits.get(0)).isBetween(Duration.ofMillis(250), Duration.ofMillis(500));
        assertThat(waits.get(1)).isBetween(Duration.ofMillis(500), Duration.ofMillis(1000));
        // The wait is part of the task's time: the clock moved by exactly what was waited.
        assertThat(clock.instant()).isEqualTo(start.plus(waits.get(0)).plus(waits.get(1)));
    }

    @Test
    void aCallThatIsThrottledThreeTimesFailsAfterThreeAttempts() throws Exception {
        User user = userWithMandate();
        clock.set(clock.instant());
        AtomicInteger attempts = new AtomicInteger();
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT) {
                attempts.incrementAndGet();
                throw new LlmThrottledException("429", null);
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(sleeper.waits()).hasSize(2);
        assertThat(number(row(id), "model_calls")).isEqualTo(2);
        assertThat(llmCallRows(id)).as("only the intent call was billed").isEqualTo(1);
    }

    @Test
    void aServerErrorIsNotRetried() throws Exception {
        User user = userWithMandate();
        AtomicInteger attempts = new AtomicInteger();
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT) {
                attempts.incrementAndGet();
                throw new IllegalStateException("503 Service Unavailable");
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();

        assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        assertThat(attempts.get()).isEqualTo(1);
        assertThat(sleeper.waits()).isEmpty();
    }

    @Test
    void backoffCountsTowardTheTimeCap() throws Exception {
        User user = userWithMandate();
        clock.set(clock.instant());
        AtomicInteger attempts = new AtomicInteger();
        // The throttled attempt itself took 100 seconds: no point waiting and trying again.
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT) {
                attempts.incrementAndGet();
                clock.set(clock.instant().plusSeconds(100));
                throw new LlmThrottledException("429", null);
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();

        assertThat(await(id, "STOPPED_LIMIT")).isEqualTo("STOPPED_LIMIT");
        assertThat(row(id).get("limit_kind")).isEqualTo("TIME");
        assertThat(attempts.get()).isEqualTo(1);
        assertThat(sleeper.waits()).isEmpty();
    }

    // ---- Active running time -----------------------------------------------------------------------------------

    /** Starts a task that runs for 20 s, asks to pay with an extra item pending, and so waits for the user. */
    private String pausedTask(User user, Instant start) throws Exception {
        productOf("pack", 20_000, "vegetables", "Limely Fresh");
        clock.set(start);
        llm.setBeforeAgentCall(index -> {
            if (index == 0) {
                clock.set(clock.instant().plusSeconds(20));
            }
        });
        String id = startTask(user, script(intentOk(), add("pack", 1), call("request_payment", "{}")))
                .get("id").asText();
        assertThat(await(id, "AWAITING_USER")).isEqualTo("AWAITING_USER");
        return id;
    }

    @Test
    void timeSpentWaitingForTheUserDoesNotCountTowardTheTimeCap() throws Exception {
        User user = userWithMandate();
        Instant start = clock.instant();
        String id = pausedTask(user, start);
        // Started at T, waiting from T+20 s.
        assertThat(number(row(id), "active_ms")).isEqualTo(20_000);
        assertThat(row(id).get("running_since")).isNull();

        // The user comes back an hour later and approves.
        clock.set(start.plusSeconds(20).plus(Duration.ofHours(1)));
        String additionId = task(user, id).get("pendingAdditions").get(0).get("id").asText();
        userPost(user, "/api/assistant/tasks/" + id + "/additions/" + additionId + "/approve", 200);
        awaitCondition(() -> jdbc.queryForObject("SELECT count(*) FROM payment_attempt", Long.class) > 0,
                "the payment to be sent after the decision");
        String state = await(id, "DONE", "AWAITING_USER", "STOPPED_LIMIT", "FAILED");

        assertThat(state).as("not stopped for TIME on resume").isNotEqualTo("STOPPED_LIMIT");
        assertThat(row(id).get("limit_kind")).isNull();
        // Only the 20 s the task actually ran; the hour of waiting is not in it.
        assertThat(number(row(id), "active_ms")).isEqualTo(20_000);
    }

    @Test
    void aModelCallAfterALongWaitIsNotStoppedForTime() throws Exception {
        User user = userWithMandate();
        Instant start = clock.instant();
        String id = pausedTask(user, start);
        clock.set(start.plusSeconds(20).plus(Duration.ofHours(1)));

        // No current flow calls the model after a wait; this keeps it right if one ever does.
        assertThatCode(() -> metered.call(uuid(id), modelRequest(id))).doesNotThrowAnyException();
    }

    @Test
    void activeTimeAddsUpAcrossRunningSegmentsAndASameStateMoveLosesNothing() throws Exception {
        User user = userWithMandate();
        Instant start = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String id = pausedTask(user, start);
        assertThat(number(row(id), "active_ms")).isEqualTo(20_000);

        // A second segment starts an hour later.
        Instant t1 = start.plusSeconds(20).plus(Duration.ofHours(1));
        assertThat(repository.transition(uuid(id), List.of("AWAITING_USER"), "RUNNING", t1)).isTrue();
        assertThat(runningSince(id)).isEqualTo(t1);

        // RUNNING to RUNNING keeps the segment's start: nothing is lost, nothing is added early.
        assertThat(repository.transition(uuid(id), List.of("RUNNING"), "RUNNING", t1.plusSeconds(10))).isTrue();
        assertThat(runningSince(id)).isEqualTo(t1);
        assertThat(number(row(id), "active_ms")).isEqualTo(20_000);

        // Leaving RUNNING closes the segment: 60 s more.
        assertThat(repository.transition(uuid(id), List.of("RUNNING"), "AWAITING_USER", t1.plusSeconds(60))).isTrue();
        assertThat(number(row(id), "active_ms")).isEqualTo(80_000);
        assertThat(row(id).get("running_since")).isNull();

        // A third segment, two hours later: 80 s done, so the cap (90 s) is reached 10 s into it.
        Instant t2 = t1.plusSeconds(60).plus(Duration.ofHours(2));
        assertThat(repository.transition(uuid(id), List.of("AWAITING_USER"), "RUNNING", t2)).isTrue();
        clock.set(t2.plusSeconds(5));
        assertThatCode(() -> metered.call(uuid(id), modelRequest(id))).doesNotThrowAnyException();
        clock.set(t2.plusSeconds(15));
        assertThatThrownBy(() -> metered.call(uuid(id), modelRequest(id)))
                .isInstanceOfSatisfying(LimitReachedException.class, e -> {
                    assertThat(e.limit()).isEqualTo(Limit.TIME);
                    assertThat(e.limitValue()).isEqualTo(90);
                    assertThat(e.observed()).isEqualTo(95);
                });
    }

    private Instant runningSince(String id) {
        return ((java.sql.Timestamp) row(id).get("running_since")).toInstant();
    }

    private LlmRequest modelRequest(String id) {
        return new LlmRequest(LlmClient.Phase.AGENT, id, "s", List.of(), List.of(), Map.of());
    }

    // ---- No transaction or connection while the model is called ---------------------------------------------------

    @Test
    void noTransactionOrConnectionIsHeldWhileWaitingOnTheModel() throws Exception {
        User user = userWithMandate();
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT && inCall.getCount() > 0) {
                inCall.countDown();
                awaitUninterruptibly(release);
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
        try {
            assertThat(inCall.await(30, TimeUnit.SECONDS)).as("the agent's model call started").isTrue();
            // The task's thread is now blocked on the model.
            HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections())
                    .as("no database connection is borrowed while the model is called").isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database() AND pid <> pg_backend_pid()
                      AND state LIKE 'idle in transaction%'""", Long.class)).isZero();
        } finally {
            release.countDown();
        }
        assertThat(await(id, "DONE")).isEqualTo("DONE");
    }

    // ---- Helpers -------------------------------------------------------------------------------------------------

    private String finishedTask(User user) throws Exception {
        llm.reset();
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
        assertThat(await(id, "DONE")).isEqualTo("DONE");
        return id;
    }

    private String attemptState(String attemptId) {
        return jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?::uuid", String.class, attemptId);
    }
}
