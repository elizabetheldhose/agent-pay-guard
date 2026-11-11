package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.EventRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import io.github.elizabetheldhose.forensic.trust.crypto.Rupees;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The one place a task reaches DONE, FAILED or CANCELLED: summary, event, ledger entry. */
@Service
public class TaskLifecycle {
    private final AssistantRepository repository;
    private final TaskEventService events;
    private final AssistantLedger ledger;
    private final ObjectMapper json;
    private final CostEstimator costs;
    private final Clock clock;

    public TaskLifecycle(AssistantRepository repository, TaskEventService events, AssistantLedger ledger,
                         ObjectMapper json, CostEstimator costs, Clock clock) {
        this.costs = costs;
        this.repository = repository;
        this.events = events;
        this.ledger = ledger;
        this.json = json;
        this.clock = clock;
    }

    /** Adds one model call's tokens and estimated cost to the task. */
    public void recordUsage(UUID taskId, io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Usage usage) {
        repository.addUsage(taskId, usage.inputTokens(), usage.outputTokens(),
                costs.microUsd(usage.inputTokens(), usage.outputTokens()));
    }

    /** @return true if this call ended the task (false if it had already ended) */
    public boolean end(UUID taskId, String state, String reason) {
        return endFrom(taskId, AssistantRepository.ACTIVE, state, reason);
    }

    /** Ends the task only if it is currently in one of the given states (cancel must not interrupt PAYING). */
    public boolean endFrom(UUID taskId, java.util.Collection<String> from, String state, String reason) {
        TaskRow task = repository.find(taskId).orElseThrow();
        String summary = summarise(task, state, reason);
        if (!repository.finish(taskId, from, state, summary, "DONE".equals(state) ? null : reason, clock.instant())) {
            return false;
        }
        repository.cancelPendingAdditions(taskId, clock.instant());
        Map<String, Object> data = new LinkedHashMap<>();
        switch (state) {
            case "DONE" -> data.put("summary", summary);
            case "FAILED" -> {
                data.put("reason", reason);
                data.put("summary", summary);
            }
            default -> data.put("summary", summary);
        }
        events.emit(taskId, state, data);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId.toString());
        payload.put("state", state);
        payload.put("attemptId", task.attemptId() == null ? null : task.attemptId().toString());
        payload.put("toolCalls", task.toolCalls());
        payload.put("reason", reason);
        ledger.append(task.userId(), "TASK_FINISHED", payload);
        return true;
    }

    /**
     * Written by code from what actually happened (never from model text), so a manipulated model
     * cannot put words in the summary. Skipped and rejected items are always listed.
     */
    String summarise(TaskRow task, String state, String reason) {
        List<String> added = new ArrayList<>();
        List<String> addedAfterOk = new ArrayList<>();
        java.util.Set<String> approved = new java.util.HashSet<>();
        List<String[]> skippedItems = new ArrayList<>();   // {additionId, text}
        List<String> rejected = new ArrayList<>();
        Long paid = null;
        for (EventRow event : repository.events(task.id(), 0)) {
            JsonNode data = parse(event.dataJson());
            switch (event.type()) {
                case "STEP" -> {
                    if ("ADDED".equals(data.path("kind").asText())) {
                        String item = data.path("name").asText() + " x" + data.path("qty").asInt();
                        if ("approval".equals(data.path("tool").asText())) {
                            addedAfterOk.add(item);
                            approved.add(data.path("additionId").asText());
                        } else {
                            added.add(item);
                        }
                    }
                }
                case "SKIPPED" -> skippedItems.add(new String[]{data.path("additionId").asText(),
                        data.path("name").asText() + " (" + stripStop(data.path("reason").asText()) + ")"});
                case "REJECTED_BY_SCOPE" -> rejected.add(
                        (data.hasNonNull("name") ? data.get("name").asText() + ": " : "")
                                + stripStop(data.path("reason").asText()));
                case "PAYMENT" -> {
                    if ("SUCCEEDED".equals(data.path("executionState").asText())) {
                        paid = data.path("amountPaise").asLong();
                    }
                }
                default -> {
                }
            }
        }
        // An item the user approved is "Added after your OK", never also "Skipped".
        List<String> skipped = skippedItems.stream().filter(s -> !approved.contains(s[0])).map(s -> s[1]).toList();
        StringBuilder out = new StringBuilder();
        if ("CANCELLED".equals(state)) {
            out.append("You cancelled this request.");
        } else if ("FAILED".equals(state)) {
            out.append("I stopped: ").append(reason).append('.');
        } else if (paid != null) {
            out.append("Paid ").append(Rupees.format(paid)).append('.');
        } else {
            out.append("Finished.");
        }
        if (!added.isEmpty()) {
            out.append(" Added: ").append(String.join(", ", added)).append('.');
        }
        if (!addedAfterOk.isEmpty()) {
            out.append(" Added after your OK: ").append(String.join(", ", addedAfterOk)).append('.');
        }
        if (!skipped.isEmpty()) {
            out.append(" Skipped: ").append(String.join("; ", skipped)).append('.');
        }
        if (!rejected.isEmpty()) {
            out.append(" Blocked: ").append(String.join("; ", rejected)).append('.');
        }
        return out.toString();
    }

    /** Removes trailing full stops so a sentence can be embedded without a doubled "..". */
    private static String stripStop(String text) {
        return text.replaceAll("[.\s]+$", "");
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }
}
