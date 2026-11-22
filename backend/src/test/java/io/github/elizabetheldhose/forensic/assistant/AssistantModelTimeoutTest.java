package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmThrottledException;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.LlmCallRow;
import io.github.elizabetheldhose.forensic.assistant.task.CostEstimator;
import io.github.elizabetheldhose.forensic.assistant.task.MeteredLlm;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A model call that does not answer within the per-call timeout (1 s here instead of 30 s), and what happens
 * when the abandoned call answers late. Scripted model only.
 */
class AssistantModelTimeoutTest extends AssistantCapsTestBase {
    @org.junit.jupiter.api.BeforeEach
    void oneSecondTimeout() {
        limits.callTimeout(Duration.ofSeconds(1));
    }

    @Autowired CostEstimator costs;
    @Autowired AssistantProperties properties;

    /** A model call that hangs until released; what happens after the release is up to the test. */
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger agentAttempts = new AtomicInteger();
    private final AtomicReference<LlmRequest> hungRequest = new AtomicReference<>();
    private final AtomicReference<Thread> worker = new AtomicReference<>();
    private final AtomicReference<RuntimeException> afterRelease = new AtomicReference<>();

    private String startHangingTask() throws Exception {
        User user = userWithMandate();
        llm.setBeforeGenerate(request -> {
            if (request.phase() == LlmClient.Phase.AGENT) {
                if (agentAttempts.incrementAndGet() == 1) {
                    hungRequest.set(request);
                    worker.set(Thread.currentThread());
                    started.countDown();
                    awaitUninterruptibly(release);
                    if (afterRelease.get() != null) {
                        throw afterRelease.get();
                    }
                }
            }
        });
        String id = startTask(user, script(intentOk(), call("finish", "{\"summary\":\"ok\"}"))).get("id").asText();
        assertThat(started.await(30, TimeUnit.SECONDS)).as("the agent's model call hung").isTrue();
        return id;
    }

    @Test
    void aTimedOutCallIsLoggedWithAnEstimatedCostCountsTowardTheDailyBudgetAndIsNotRetried() throws Exception {
        String id = startHangingTask();
        try {
            assertThat(await(id, "FAILED")).isEqualTo("FAILED");
        } finally {
            release.countDown();
        }

        assertThat(agentAttempts.get()).as("no retry after a timeout").isEqualTo(1);
        assertThat(sleeper.waits()).isEmpty();
        assertThat(row(id).get("fail_reason").toString()).contains("1 seconds");

        List<LlmCallRow> calls = repository.llmCalls(uuid(id));
        assertThat(calls).hasSize(2);
        assertThat(calls.getFirst().timedOut()).isFalse();
        LlmCallRow timedOut = calls.getLast();
        assertThat(timedOut.timedOut()).isTrue();
        assertThat(timedOut.phase()).isEqualTo("AGENT");
        // Estimated: the input as it was sent, and the most the model could have written.
        long estimatedInput = MeteredLlm.estimateInputTokens(hungRequest.get());
        assertThat(timedOut.inputTokens()).isEqualTo(estimatedInput);
        assertThat(timedOut.outputTokens()).isEqualTo(properties.llm().maxOutputTokens());
        assertThat(timedOut.costMicroUsd()).isEqualTo(costs.microUsd(estimatedInput, properties.llm().maxOutputTokens()));

        // The task's totals include it, and so does the day's APP spend.
        Map<String, Object> task = row(id);
        assertThat(number(task, "est_cost_micro_usd")).isEqualTo(calls.stream().mapToLong(LlmCallRow::costMicroUsd).sum());
        assertThat(repository.appCostMicroUsd(Instant.EPOCH, Instant.now().plus(Duration.ofDays(2))))
                .isEqualTo(number(task, "est_cost_micro_usd"));
        assertThat(number(task, "model_calls")).isEqualTo(2);
    }

    @Test
    void anAnswerThatArrivesAfterTheTimeoutIsDiscarded() throws Exception {
        String id = startHangingTask();
        Map<String, Object> before;
        long rowsBefore;
        int recordedBefore;
        try {
            assertThat(await(id, "FAILED")).isEqualTo("FAILED");
            before = row(id);
            rowsBefore = llmCallRows(id);
            recordedBefore = llm.recorded().size();
        } finally {
            // Nothing to throw: the hung call will answer normally, but far too late.
            release.countDown();
        }

        Thread late = worker.get();
        late.join(Duration.ofSeconds(10));
        assertThat(late.isAlive()).as("the abandoned call has finished").isFalse();
        int recordedAtStop = recordedBefore;
        awaitCondition(() -> llm.recorded().size() > recordedAtStop, "the late answer to be produced");

        // Its answer was produced, and thrown away: no second row, nothing added to the task.
        assertThat(llmCallRows(id)).isEqualTo(rowsBefore).isEqualTo(2);
        Map<String, Object> after = row(id);
        assertThat(after.get("state")).isEqualTo("FAILED");
        for (String column : List.of("input_tokens", "output_tokens", "est_cost_micro_usd", "model_calls", "tool_calls")) {
            assertThat(number(after, column)).as(column).isEqualTo(number(before, column));
        }
        assertThat(eventTypes(id).getLast()).isEqualTo("FAILED");
    }

    @Test
    void aFailureOrThrottleThatArrivesAfterTheTimeoutChangesNothingAndStartsNoRetry() throws Exception {
        afterRelease.set(new LlmThrottledException("429, but too late", null));
        String id = startHangingTask();
        Map<String, Object> before;
        try {
            assertThat(await(id, "FAILED")).isEqualTo("FAILED");
            before = row(id);
        } finally {
            release.countDown();
        }
        Thread late = worker.get();
        late.join(Duration.ofSeconds(10));
        assertThat(late.isAlive()).isFalse();

        assertThat(agentAttempts.get()).as("the late throttle did not cause another attempt").isEqualTo(1);
        assertThat(sleeper.waits()).isEmpty();
        assertThat(llmCallRows(id)).isEqualTo(2);
        Map<String, Object> after = row(id);
        assertThat(after.get("state")).isEqualTo("FAILED");
        for (String column : List.of("input_tokens", "output_tokens", "est_cost_micro_usd", "model_calls")) {
            assertThat(number(after, column)).as(column).isEqualTo(number(before, column));
        }
    }
}
