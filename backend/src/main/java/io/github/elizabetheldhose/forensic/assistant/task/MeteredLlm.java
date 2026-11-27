package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmCallException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Usage;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmThrottledException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmTimeoutException;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import io.github.elizabetheldhose.forensic.assistant.task.LimitReachedException.Limit;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits.Caps;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The only way the assistant calls the model. Every call is written to {@code assistant_llm_call}
 * (tokens as the provider reported them, cost at the prices configured now) and added to the task's totals,
 * including a call whose answer turned out to be unusable but was still billed.
 *
 * <p>It is also where the safety caps live. Before each call it checks the task's call, token and active-time
 * caps and (for APP calls) the app-wide daily budget, and throws {@link LimitReachedException} if one is hit.
 * A call that does not answer within the per-call timeout is logged with an estimated cost and is never
 * retried. A throttled call is retried (up to {@value #MAX_ATTEMPTS} attempts in all, with backoff) and counts
 * as one model call.</p>
 *
 * <p>No transaction or connection is ever held while the model is called: the checks are plain single
 * statements, the call runs on its own thread, and recording is its own short transaction afterwards. The
 * thread that calls the model never writes to the database, so a call abandoned after a timeout cannot add
 * a second row or touch the task's totals if it finishes late.</p>
 */
@Component
public class MeteredLlm {
    /** Attempts per model call, the first included, when the provider throttles. */
    static final int MAX_ATTEMPTS = 3;

    private final LlmClient llm;
    private final AssistantRepository repository;
    private final CostEstimator costs;
    private final AssistantProperties properties;
    private final LlmLimits limits;
    private final Sleeper sleeper;
    private final Clock clock;
    private final LlmCallSource callSource;
    private final ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor();

    public MeteredLlm(LlmClient llm, AssistantRepository repository, CostEstimator costs,
                      AssistantProperties properties, LlmLimits limits, Sleeper sleeper, Clock clock,
                      LlmCallSource callSource) {
        this.llm = llm;
        this.repository = repository;
        this.costs = costs;
        this.properties = properties;
        this.limits = limits;
        this.sleeper = sleeper;
        this.clock = clock;
        this.callSource = callSource;
    }

    @PreDestroy
    void shutdown() {
        callers.shutdownNow();
    }

    /** A call made while running a task, for whoever {@link LlmCallSource} says (APP in the application). */
    public LlmResponse call(UUID taskId, LlmRequest request) {
        return call(taskId, callSource.current(), request);
    }

    /** @param source APP (counts toward the daily budget) or EVAL (does not) */
    public LlmResponse call(UUID taskId, String source, LlmRequest request) {
        Caps caps = limits.caps();
        checkBeforeCall(taskId, source, caps);
        checkContextWindow(request);
        repository.countModelCall(taskId);

        for (int attempt = 1; ; attempt++) {
            AtomicBoolean abandoned = new AtomicBoolean();
            Future<LlmResponse> future = callers.submit(() -> {
                LlmResponse response = llm.generate(request);
                if (abandoned.get()) {
                    throw new IllegalStateException("Answer arrived after the call was abandoned");
                }
                return response;
            });
            try {
                LlmResponse response = future.get(caps.callTimeout().toMillis(), TimeUnit.MILLISECONDS);
                record(taskId, source, request, response.usage(), false);
                return response;
            } catch (TimeoutException late) {
                abandoned.set(true);
                future.cancel(true);
                throw timedOut(taskId, source, request, caps);
            } catch (InterruptedException interrupted) {
                abandoned.set(true);
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for the model");
            } catch (ExecutionException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof LlmCallException billed) {
                    record(taskId, source, request, billed.usage(), false);
                    throw billed;
                }
                if (cause instanceof LlmTimeoutException) {
                    throw timedOut(taskId, source, request, caps);
                }
                if (cause instanceof LlmThrottledException throttled) {
                    if (attempt >= MAX_ATTEMPTS) {
                        throw throttled;
                    }
                    backoff(taskId, attempt, caps);
                    continue;
                }
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("The model call failed", cause);
            }
        }
    }

    /** Whether the INTENT step is guaranteed to answer through submit_scope (see {@link LlmClient#forcesToolChoice}). */
    public boolean forcesToolChoice() {
        return llm.forcesToolChoice();
    }

    // ---- Checks before a call -----------------------------------------------------------------------

    /**
     * For a provider with a fixed context window: refuse a request that, with room for the reply, would not fit.
     * Runs before the call is counted, so nothing is counted or recorded for a request that was never sent.
     * The estimate is deliberately pessimistic (3 characters per token).
     */
    private void checkContextWindow(LlmRequest request) {
        limits.contextGuardTokens().ifPresent(guard -> {
            long estimate = (characters(request) + 2) / 3 + properties.llm().maxOutputTokens();
            if (estimate >= guard) {
                throw new ContextWindowExceededException(estimate, guard);
            }
        });
    }

    private void checkBeforeCall(UUID taskId, String source, Caps caps) {
        TaskRow task = repository.find(taskId).orElseThrow();
        Instant now = clock.instant();
        if (task.modelCalls() >= caps.maxCalls()) {
            throw new LimitReachedException(Limit.CALLS, caps.maxCalls(), task.modelCalls());
        }
        long tokens = task.inputTokens() + task.outputTokens();
        if (tokens >= caps.maxTotalTokens()) {
            throw new LimitReachedException(Limit.TOKENS, caps.maxTotalTokens(), tokens);
        }
        checkTime(task, now, caps);
        if (AssistantRepository.SOURCE_APP.equals(source)) {
            long day = limits.dailyBudgetMicroUsd();
            var zone = limits.budgetZone();
            Instant dayStart = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
            Instant dayEnd = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant();
            long spent = repository.appCostMicroUsd(dayStart, dayEnd);
            if (spent >= day) {
                throw new LimitReachedException(Limit.DAILY_BUDGET, day, spent);
            }
        }
    }

    /** Active running time: closed RUNNING segments plus the current one. Waiting for the user does not count. */
    private void checkTime(TaskRow task, Instant now, Caps caps) {
        long elapsedMs = task.activeMs()
                + (task.runningSince() == null ? 0 : Math.max(0, Duration.between(task.runningSince(), now).toMillis()));
        if (elapsedMs >= caps.maxDuration().toMillis()) {
            // Whole seconds, to the nearest: stored times are in microseconds, so 100 s can read back as 99.999999 s.
            throw new LimitReachedException(Limit.TIME, caps.maxDuration().toSeconds(), Math.round(elapsedMs / 1000.0));
        }
    }

    // ---- Retry on throttling --------------------------------------------------------------------------

    /** Exponential backoff with jitter (half to full of the step), never past the time cap. */
    private void backoff(UUID taskId, int attempt, Caps caps) {
        TaskRow task = repository.find(taskId).orElseThrow();
        checkTime(task, clock.instant(), caps);
        long stepMs = Math.min(caps.retryMaxDelay().toMillis(), caps.retryBaseDelay().toMillis() << (attempt - 1));
        long jitteredMs = stepMs <= 0 ? 0 : ThreadLocalRandom.current().nextLong(stepMs / 2, stepMs + 1);
        try {
            sleeper.sleep(Duration.ofMillis(jitteredMs));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry the model");
        }
        // The wait counts toward the time cap, so look again before calling.
        checkTime(repository.find(taskId).orElseThrow(), clock.instant(), caps);
    }

    // ---- Recording ------------------------------------------------------------------------------------

    private LlmTimeoutException timedOut(UUID taskId, String source, LlmRequest request, Caps caps) {
        // The answer never arrived, so the usage is unknown: estimate it (input as sent, output at its maximum).
        Usage estimate = new Usage(estimateInputTokens(request), properties.llm().maxOutputTokens());
        record(taskId, source, request, estimate, true);
        return new LlmTimeoutException(caps.callTimeout().toSeconds());
    }

    private void record(UUID taskId, String source, LlmRequest request, Usage usage, boolean timedOut) {
        AssistantProperties.Llm settings = properties.llm();
        repository.recordLlmCall(taskId, source, request.phase().name(), settings.provider(),
                settings.bedrock() || settings.usesOllama() ? settings.modelId() : settings.provider(), usage.inputTokens(),
                usage.outputTokens(), costs.microUsd(usage.inputTokens(), usage.outputTokens()), clock.instant(),
                timedOut);
    }

    /** About four characters per token over everything sent to the model: the same stand-in the scripted client uses. */
    public static long estimateInputTokens(LlmRequest request) {
        return Math.max(1, characters(request) / 4);
    }

    /** Characters in everything sent to the model: system prompt, messages, tool calls and tool definitions. */
    private static long characters(LlmRequest request) {
        long chars = request.systemPrompt() == null ? 0 : request.systemPrompt().length();
        if (request.messages() != null) {
            for (var message : request.messages()) {
                chars += message.text() == null ? 0 : message.text().length();
                if (message.toolCalls() != null) {
                    for (var call : message.toolCalls()) {
                        chars += call.name().length() + String.valueOf(call.arguments()).length();
                    }
                }
            }
        }
        if (request.tools() != null) {
            for (var tool : request.tools()) {
                chars += tool.name().length() + (tool.description() == null ? 0 : tool.description().length())
                        + String.valueOf(tool.inputSchema()).length();
            }
        }
        return chars;
    }
}
