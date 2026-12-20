package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.AttemptState;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.EventRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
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
    private final Clock clock;

    public TaskLifecycle(AssistantRepository repository, TaskEventService events, AssistantLedger ledger,
                         ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.events = events;
        this.ledger = ledger;
        this.json = json;
        this.clock = clock;
    }

    /** @return true if this call ended the task (false if it had already ended) */
    public boolean end(UUID taskId, String state, String reason) {
        return endFrom(taskId, AssistantRepository.ACTIVE, state, reason);
    }

    /** Ends the task only if it is currently in one of the given states (cancel must not interrupt PAYING). */
    public boolean endFrom(UUID taskId, java.util.Collection<String> from, String state, String reason) {
        return endFrom(taskId, from, state, reason, null);
    }

    /**
     * A safety cap or the daily budget stopped the task: it ends as STOPPED_LIMIT and the ledger records which
     * limit, its value and what was observed. Unlike a cancel this does NOT touch a payment request already
     * waiting for the user (NEEDS_USER): that stays approvable until it expires, as before. Pending additions
     * are cancelled, as for every final state, because a finished task cannot resolve them.
     *
     * @return true if this call ended the task (false if it had already ended)
     */
    public boolean stopLimit(UUID taskId, LimitReachedException reached) {
        return endFrom(taskId, AssistantRepository.ACTIVE, "STOPPED_LIMIT", reached.reason(), reached);
    }

    private boolean endFrom(UUID taskId, java.util.Collection<String> from, String state, String reason,
                            LimitReachedException reached) {
        TaskRow task = repository.find(taskId).orElseThrow();
        String summary = summarise(task, state, reason, paymentOf(task));
        AssistantRepository.StoppedBy stoppedBy = reached == null ? null
                : new AssistantRepository.StoppedBy(reached.limit().name(), reached.limitValue(), reached.observed());
        if (!repository.finish(taskId, from, state, summary, "DONE".equals(state) ? null : reason, clock.instant(),
                stoppedBy)) {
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
            case "STOPPED_LIMIT" -> {
                data.put("reason", reason);
                data.put("summary", summary);
                data.put("limit", limitMap(reached));
            }
            default -> data.put("summary", summary);
        }
        events.emit(taskId, state, data);

        if (reached != null) {
            Map<String, Object> limit = new LinkedHashMap<>();
            limit.put("taskId", taskId.toString());
            limit.putAll(limitMap(reached));
            ledger.append(task.userId(), "ASSISTANT_LIMIT_REACHED", limit);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId.toString());
        payload.put("state", state);
        payload.put("attemptId", task.attemptId() == null ? null : task.attemptId().toString());
        payload.put("toolCalls", task.toolCalls());
        payload.put("reason", reason);
        ledger.append(task.userId(), "TASK_FINISHED", payload);
        return true;
    }

    /** Which limit, its configured value, what was observed, and the unit of both. */
    static Map<String, Object> limitMap(LimitReachedException reached) {
        Map<String, Object> limit = new LinkedHashMap<>();
        limit.put("limit", reached.limit().name());
        limit.put("limitValue", reached.limitValue());
        limit.put("observed", reached.observed());
        limit.put("unit", reached.limit().unit());
        return limit;
    }

    /**
     * Written by code from what actually happened (never from model text), so a manipulated model
     * cannot put words in the summary. Skipped and rejected items are always listed.
     */
    String summarise(TaskRow task, String state, String reason, AttemptState payment) {
        List<String> added = new ArrayList<>();
        List<String> addedAfterOk = new ArrayList<>();
        java.util.Set<String> approved = new java.util.HashSet<>();
        List<String[]> skippedItems = new ArrayList<>();   // {additionId, text}
        List<String> rejected = new ArrayList<>();
        List<String> leftOut = List.of();   // cart lines the payment did not cover, as of the last payment request
        for (EventRow event : repository.events(task.id(), 0)) {
            JsonNode data = parse(event.dataJson());
            switch (event.type()) {
                case "CART_READY" -> leftOut = leftOutOf(data);
                case "STEP" -> {
                    if (data.has("leftOut")) {
                        leftOut = leftOutOf(data);   // the "nothing to pay for" step
                    }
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
                default -> {
                }
            }
        }
        // An item the user approved is "Added after your OK", never also "Skipped".
        List<String> skipped = skippedItems.stream().filter(s -> !approved.contains(s[0])).map(s -> s[1]).toList();
        StringBuilder out = new StringBuilder();
        if ("CANCELLED".equals(state)) {
            out.append("You cancelled this request.");
        } else if (payment != null) {
            // The payment part always comes from the stored payment state, never from a frozen event.
            if (("FAILED".equals(state) || "STOPPED_LIMIT".equals(state))
                    && !PaymentText.settled(payment.state(), payment.executionState())
                    && !isUnsettledReview(payment) && reason != null) {
                out.append("I stopped: ").append(PaymentText.stripStop(reason)).append(". ");
            }
            out.append(PaymentText.sentence(payment.state(), payment.executionState(), payment.failedCheck(),
                    payment.reason(), payment.amountPaise()));
        } else if ("FAILED".equals(state) || "STOPPED_LIMIT".equals(state)) {
            out.append("I stopped: ").append(reason).append('.');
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
        if (!leftOut.isEmpty() && !"CANCELLED".equals(state)) {
            out.append(" Your cart still has ").append(String.join(", ", leftOut))
                    .append(" (not included in this payment).");
        }
        return out.toString();
    }

    /** "Curd" or "Whole Milk x2": every line still in the cart that this task's payment does not cover. */
    private static List<String> leftOutOf(JsonNode data) {
        List<String> items = new ArrayList<>();
        for (JsonNode line : data.path("leftOut")) {
            int quantity = line.path("quantity").asInt(1);
            items.add(line.path("name").asText() + (quantity > 1 ? " x" + quantity : ""));
        }
        return items;
    }

    private static boolean isUnsettledReview(AttemptState payment) {
        return "MANUAL_REVIEW".equals(payment.executionState()) || "UNKNOWN".equals(payment.executionState());
    }

    /** Removes trailing full stops so a sentence can be embedded without a doubled "..". */
    private static String stripStop(String text) {
        return PaymentText.stripStop(text);
    }

    /** The attempt's current stored state, or null when the task has no payment attempt. */
    AttemptState paymentOf(TaskRow task) {
        return task.attemptId() == null ? null
                : repository.attemptState(task.attemptId(), task.userId()).orElse(null);
    }

    /**
     * The summary as it is read now: rebuilt from the task's events and the payment's current stored state,
     * so a payment that settles after the task ended (UNKNOWN or MANUAL_REVIEW, then SUCCEEDED) is never
     * described by an old sentence. A task that has not finished keeps whatever is stored.
     */
    public String currentSummary(TaskRow task) {
        if (!AssistantRepository.TERMINAL.contains(task.state())) {
            return task.summary();
        }
        return summarise(task, task.state(), task.failReason(), paymentOf(task));
    }

    /** What the payment card shows for this task, read from the stored attempt right now (null: no payment). */
    public Map<String, Object> paymentView(TaskRow task) {
        AttemptState attempt = paymentOf(task);
        return attempt == null ? null : paymentData(attempt, task.userId());
    }

    /** The PAYMENT event body, also used for the task's live payment view. */
    public Map<String, Object> paymentData(AttemptState attempt, long userId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("attemptId", attempt.id().toString());
        data.put("gateState", attempt.state());
        data.put("executionState", attempt.executionState());
        data.put("failedCheck", attempt.failedCheck());
        data.put("reason", attempt.reason());
        data.put("amountPaise", attempt.amountPaise());
        data.put("reasons", "NEEDS_USER".equals(attempt.state()) ? reasons(attempt.id(), userId) : List.of());
        return data;
    }

    /**
     * Why the gate asked the user, as [{code, sellerName}], read from the checks the gate stored in the
     * ledger for this attempt. sellerName is null for a reason that is not about one seller (ASK_ABOVE).
     */
    public List<Map<String, Object>> reasons(UUID attemptId, long userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        String payload = repository.decisionPayload(attemptId, userId).orElse(null);
        if (payload == null) {
            return out;
        }
        JsonNode stored = parse(payload);
        Map<String, List<String>> productsBySeller = repository.snapshotProductsBySeller(attemptId, userId);
        for (JsonNode check : stored.path("checks")) {
            if (!"NEEDS_USER".equals(check.path("result").asText())) {
                continue;
            }
            String name = check.path("check").asText();
            String code = switch (name) {
                case "SELLER_UNVERIFIED" -> "SELLER_UNVERIFIED";
                case "SELLER" -> "NEW_SELLER";
                case "ASK_ABOVE" -> "ASK_ABOVE";
                default -> null;
            };
            if (code == null) {
                continue;
            }
            JsonNode sellers = null;
            for (JsonNode entry : stored.path("sellerReasons")) {
                if (name.equals(entry.path("check").asText())) {
                    sellers = entry.path("sellers");
                }
            }
            if (sellers != null && sellers.isArray() && !sellers.isEmpty()) {
                for (JsonNode seller : sellers) {
                    out.add(reasonItem(code, seller.asText(), productsBySeller.get(seller.asText())));
                }
            } else {
                out.add(reasonItem(code, null, null));
            }
        }
        return out;
    }

    /** lines: the cart lines (product names) from this seller, from the stored snapshot; empty when not about a seller. */
    private static Map<String, Object> reasonItem(String code, String sellerName, List<String> lines) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("sellerName", sellerName);
        item.put("lines", lines == null ? List.of() : lines);
        return item;
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }
}
