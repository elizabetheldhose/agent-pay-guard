package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Message;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Phase;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolCall;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.UsualItem;
import io.github.elizabetheldhose.forensic.assistant.tools.TaskContext;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolExecutor;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolExecutor.Outcome;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolSchemas;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/** Runs the agent loop: ask the model, run its tool calls through the tool layer, repeat. */
@Slf4j
@Component
public class TaskRunner {
    private final AssistantProperties properties;
    private final AssistantRepository repository;
    private final LlmClient llm;
    private final ToolSchemas schemas;
    private final ToolExecutor tools;
    private final TaskLifecycle lifecycle;
    private final TaskEventService events;
    private final ObjectMapper json;
    private final Clock clock;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public TaskRunner(AssistantProperties properties, AssistantRepository repository, LlmClient llm,
                      ToolSchemas schemas, ToolExecutor tools, TaskLifecycle lifecycle, TaskEventService events,
                      ObjectMapper json, Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.llm = llm;
        this.schemas = schemas;
        this.tools = tools;
        this.lifecycle = lifecycle;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public void start(UUID taskId) {
        executor.execute(() -> guarded(taskId, () -> runLoop(taskId)));
    }

    public void resumeAsync(UUID taskId) {
        executor.execute(() -> guarded(taskId, () -> resume(taskId)));
    }

    private void guarded(UUID taskId, Runnable body) {
        try {
            body.run();
        } catch (RuntimeException e) {
            // Class name only: an exception message could carry data we never want in a log.
            log.warn("Assistant task {} stopped by {}", taskId, e.getClass().getSimpleName());
            try {
                lifecycle.end(taskId, "FAILED", "Something went wrong on my side, so I stopped");
            } catch (RuntimeException ignored) {
                log.warn("Assistant task {} could not be closed after {}", taskId, e.getClass().getSimpleName());
            }
        }
    }

    /** Builds the tool layer's view of a task from the stored (immutable) task row. */
    public TaskContext context(TaskRow task) {
        TaskScope scope;
        try {
            scope = json.readValue(task.scopeJson(), TaskScope.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored scope is unreadable");
        }
        Map<String, Integer> usual = repository.usualItems(task.userId()).stream()
                .collect(Collectors.toMap(UsualItem::slug, UsualItem::usualQuantity));
        return new TaskContext(task.id(), task.userId(), task.agentId(), task.mandateId(), scope,
                repository.baselineBySlug(task.id()), usual);
    }

    void runLoop(UUID taskId) {
        TaskRow task = repository.find(taskId).orElseThrow();
        TaskContext ctx = context(task);
        List<Message> messages = new ArrayList<>();
        messages.add(Message.user("Task: " + task.message() + "\nScope (enforced by the system): "
                + scopeText(ctx.scope)));
        while (true) {
            task = repository.find(taskId).orElseThrow();
            if (!"RUNNING".equals(task.state())) {
                return;
            }
            if (!clock.instant().isBefore(task.deadlineAt())) {
                lifecycle.end(taskId, "FAILED", "That took longer than " + properties.maxDuration().toSeconds()
                        + " seconds, so I stopped");
                return;
            }
            LlmResponse response = llm.generate(new LlmRequest(Phase.AGENT, taskId.toString(), Prompts.AGENT,
                    List.copyOf(messages), schemas.definitions(), Map.of()));
            lifecycle.recordUsage(taskId, response.usage());
            if (response.isFinal()) {
                // A final message without finish(): treat it as finish.
                tools.execute(ctx, new ToolCall("final", ToolSchemas.FINISH,
                        json.createObjectNode().put("summary", abbreviate(response.text()))));
                return;
            }
            messages.add(Message.assistant(response.text(), response.toolCalls()));
            for (ToolCall call : response.toolCalls()) {
                if (!repository.tryCountToolCall(taskId, properties.maxToolCalls())) {
                    lifecycle.end(taskId, "FAILED", "I used more than " + properties.maxToolCalls()
                            + " steps, so I stopped");
                    return;
                }
                Outcome outcome = tools.execute(ctx, call);
                messages.add(Message.tool(call.id(), outcome.content()));
                if (outcome.endsLoop()) {
                    return;
                }
            }
        }
    }

    /**
     * After the user has decided every pending addition: the task continues in code. If the model had
     * asked to pay, the payment is requested again (no model call needed); otherwise the task is done.
     */
    void resume(UUID taskId) {
        TaskRow task = repository.find(taskId).orElseThrow();
        if (!"AWAITING_USER".equals(task.state()) || task.attemptId() != null
                || repository.countPending(taskId) > 0) {
            return;
        }
        if (!repository.transition(taskId, List.of("AWAITING_USER"), "RUNNING", clock.instant())) {
            return;
        }
        events.emit(taskId, "STATE", Map.of("state", "RUNNING"));
        if (!task.paymentRequested()) {
            lifecycle.end(taskId, "DONE", null);
            return;
        }
        TaskContext ctx = context(task);
        Outcome outcome = tools.execute(ctx, new ToolCall("resume", ToolSchemas.REQUEST_PAYMENT,
                json.createObjectNode()));
        if (!outcome.endsLoop()) {
            lifecycle.end(taskId, "FAILED", failureText(ctx, outcome.content()));
        }
    }

    private String failureText(TaskContext ctx, String content) {
        try {
            JsonNode node = json.readTree(content);
            if (node.hasNonNull("message")) {
                return node.get("message").asText();
            }
            if (node.hasNonNull("reason")) {
                return "Payment was blocked by InstantTrust: " + node.get("reason").asText();
            }
        } catch (JsonProcessingException ignored) {
            // fall through
        }
        return "I couldn't send the payment";
    }

    private String scopeText(TaskScope scope) {
        try {
            return json.writeValueAsString(scope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String abbreviate(String text) {
        String t = text == null || text.isBlank() ? "Done." : text.strip();
        return t.length() > 600 ? t.substring(0, 600) : t;
    }
}
