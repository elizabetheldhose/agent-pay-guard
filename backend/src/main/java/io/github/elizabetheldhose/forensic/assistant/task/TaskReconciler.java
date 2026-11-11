package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.AttemptState;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Follows tasks that are waiting on something outside the model: the user's decision on a payment
 * (existing approve/decline endpoints, which this does not change) and the executor's progress.
 * It only reads the payment's state and moves the task along; it never approves anything.
 */
@Slf4j
@Component
public class TaskReconciler {
    private static final Duration MAX_WAIT = Duration.ofHours(24);

    private final AssistantProperties properties;
    private final AssistantRepository repository;
    private final TaskRunner runner;
    private final TaskLifecycle lifecycle;
    private final TaskEventService events;
    private final Clock clock;

    public TaskReconciler(AssistantProperties properties, AssistantRepository repository, TaskRunner runner,
                          TaskLifecycle lifecycle, TaskEventService events, Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.runner = runner;
        this.lifecycle = lifecycle;
        this.events = events;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 1000)
    void scheduled() {
        if (properties.enabled() && properties.reconcilerEnabled()) {
            tick();
        }
    }

    /** One pass over every task waiting on the user or on a payment. Safe to call at any time. */
    public void tick() {
        for (TaskRow task : repository.inStates(List.of("AWAITING_USER", "PAYING"))) {
            try {
                reconcile(task);
            } catch (RuntimeException e) {
                log.warn("Assistant task {} could not be reconciled: {}", task.id(), e.getClass().getSimpleName());
            }
        }
    }

    private void reconcile(TaskRow task) {
        if (task.attemptId() == null) {
            if (!"AWAITING_USER".equals(task.state())) {
                return;
            }
            if (repository.countPending(task.id()) == 0) {
                runner.resume(task.id());
            } else if (!clock.instant().isBefore(task.createdAt().plus(MAX_WAIT))) {
                lifecycle.end(task.id(), "FAILED", "You didn't answer within 24 hours");
            }
            return;
        }
        AttemptState attempt = repository.attemptState(task.attemptId(), task.userId()).orElse(null);
        if (attempt == null) {
            lifecycle.end(task.id(), "FAILED", "The payment could not be found");
            return;
        }
        String signature = AssistantRepository.paymentSig(attempt.state(), attempt.executionState());
        if (!signature.equals(task.paymentSig())) {
            repository.setPaymentSig(task.id(), signature);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("attemptId", attempt.id().toString());
            data.put("gateState", attempt.state());
            data.put("executionState", attempt.executionState());
            data.put("failedCheck", attempt.failedCheck());
            data.put("reason", attempt.reason());
            data.put("amountPaise", attempt.amountPaise());
            events.emit(task.id(), "PAYMENT", data);
        }
        switch (attempt.state()) {
            case "APPROVED" -> {
                if ("AWAITING_USER".equals(task.state())
                        && repository.transition(task.id(), List.of("AWAITING_USER"), "PAYING", clock.instant())) {
                    events.emit(task.id(), "STATE", Map.of("state", "PAYING"));
                }
                String execution = attempt.executionState() == null ? "" : attempt.executionState();
                switch (execution) {
                    case "SUCCEEDED" -> lifecycle.end(task.id(), "DONE", null);
                    case "FAILED" -> lifecycle.end(task.id(), "FAILED", "The payment didn't go through");
                    case "CANCELLED" -> lifecycle.end(task.id(), "FAILED",
                            "The payment was cancelled because your limits were revoked");
                    case "MANUAL_REVIEW" -> lifecycle.end(task.id(), "FAILED",
                            "The payment needs a manual check and won't be retried automatically");
                    default -> {
                    }
                }
            }
            case "REJECTED" -> lifecycle.end(task.id(), "FAILED", "You declined this payment");
            case "EXPIRED" -> lifecycle.end(task.id(), "FAILED", "You didn't answer within 24 hours");
            default -> {
            }
        }
    }
}
