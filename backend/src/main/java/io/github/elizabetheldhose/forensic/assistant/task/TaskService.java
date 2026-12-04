package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.agent.ManagedAgentService;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmRequest;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.LlmResponse;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Message;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.Phase;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolCall;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmClient.ToolDefinition;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmContextTruncatedException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmModelNotFoundException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmTimeoutException;
import io.github.elizabetheldhose.forensic.assistant.llm.LlmUnavailableException;
import io.github.elizabetheldhose.forensic.assistant.llm.Script;
import io.github.elizabetheldhose.forensic.assistant.llm.ScriptedLlmClient;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.AdditionRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.TaskRow;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.UsualItem;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.AdditionDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.LimitDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.MandateSummaryDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.StatusDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.TaskDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.UsageDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskScope.Limits;
import io.github.elizabetheldhose.forensic.assistant.tools.CatalogText;
import io.github.elizabetheldhose.forensic.assistant.tools.ToolSchemas;
import io.github.elizabetheldhose.forensic.cart.exception.InvalidCartRequestException;
import io.github.elizabetheldhose.forensic.cart.exception.OutOfStockException;
import io.github.elizabetheldhose.forensic.cart.service.CartService;
import io.github.elizabetheldhose.forensic.demo.DemoProperties;
import io.github.elizabetheldhose.forensic.demo.DemoScenarios;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptApprovalService;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateDto;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateService;
import io.github.elizabetheldhose.forensic.trust.payment.UnresolvedPayments;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Creates tasks (intent step), reads them, cancels them, and applies the user's decisions on additions. */
@Slf4j
@Service
public class TaskService {
    public static final String DEMO_MESSAGE = "Restock my basics: bananas, tomatoes and milk. Keep it under ₹1,000.";
    private static final Duration RATE_WINDOW = Duration.ofHours(1);

    private final AssistantProperties properties;
    private final AssistantRepository repository;
    private final ManagedAgentService managedAgents;
    private final MandateService mandates;
    private final MeteredLlm llm;
    private final ObjectProvider<ScriptedLlmClient> scripted;
    private final TaskRunner runner;
    private final TaskLifecycle lifecycle;
    private final TaskEventService events;
    private final AssistantLedger ledger;
    private final CostEstimator costs;
    private final CartService carts;
    private final AttemptApprovalService approvals;
    private final UnresolvedPayments unresolvedPayments;
    private final ToolSchemas schemas;
    private final ObjectMapper json;
    private final Clock clock;
    private final DemoProperties demo;
    private final ObjectProvider<DemoScenarios> demoScenarios;

    public TaskService(AssistantProperties properties, AssistantRepository repository,
                       ManagedAgentService managedAgents, MandateService mandates, MeteredLlm llm,
                       ObjectProvider<ScriptedLlmClient> scripted, TaskRunner runner, TaskLifecycle lifecycle,
                       TaskEventService events, AssistantLedger ledger, CostEstimator costs, CartService carts,
                       AttemptApprovalService approvals, UnresolvedPayments unresolvedPayments, ToolSchemas schemas, ObjectMapper json, Clock clock,
                       DemoProperties demo, ObjectProvider<DemoScenarios> demoScenarios) {
        this.properties = properties;
        this.repository = repository;
        this.managedAgents = managedAgents;
        this.mandates = mandates;
        this.llm = llm;
        this.scripted = scripted;
        this.runner = runner;
        this.lifecycle = lifecycle;
        this.events = events;
        this.ledger = ledger;
        this.costs = costs;
        this.carts = carts;
        this.approvals = approvals;
        this.unresolvedPayments = unresolvedPayments;
        this.schemas = schemas;
        this.json = json;
        this.clock = clock;
        this.demo = demo;
        this.demoScenarios = demoScenarios;
    }

    public void requireEnabled() {
        if (!properties.enabled()) {
            throw new TrustProblem(HttpStatus.SERVICE_UNAVAILABLE, "Assistant is off", "assistant_disabled",
                    "The Limely Assistant is not available on this server.");
        }
    }

    // ---- Status ----------------------------------------------------------------------------

    public StatusDto status(long userId) {
        Optional<Agent> agent = properties.enabled() ? managedAgents.findActive(userId) : Optional.empty();
        MandateSummaryDto mandate = agent.flatMap(a -> activeMandate(userId, a))
                .map(m -> new MandateSummaryDto(m.id(), m.thisWeek().remainingPaise(), m.perOrderLimitPaise(),
                        m.allowedCategories())).orElse(null);
        return new StatusDto(properties.enabled(), properties.devDemo() && scripted.getIfAvailable() != null,
                agent.map(Agent::agentId).orElse(null), mandate,
                repository.activeForUser(userId).map(TaskRow::id).orElse(null));
    }

    private Optional<MandateDto> activeMandate(long userId, Agent agent) {
        return mandates.list(userId).stream()
                .filter(m -> m.agentId().equals(agent.agentId()) && "ACTIVE".equals(m.status())).findFirst();
    }

    // ---- Create (intent step) ---------------------------------------------------------------

    /** Dev only: runs the built-in demo script instead of a model. */
    public TaskDto createDemo(long userId) {
        requireEnabled();
        ScriptedLlmClient client = scripted.getIfAvailable();
        if (!properties.devDemo() || client == null) {
            throw TrustProblem.notFound("Demo script");
        }
        client.enqueue(Script.load(json, "demo"));
        return create(userId, DEMO_MESSAGE);
    }

    /** A free-text request. Refused in the hosted demo, which offers prepared scenarios only. */
    public TaskDto create(long userId, String rawMessage) {
        if (demo.enabled()) {
            throw new TrustProblem(HttpStatus.FORBIDDEN, "Not available in the demo", "demo_free_text_disabled",
                    "The demo runs prepared scenarios only. Pick one of the buttons.");
        }
        return createTask(userId, rawMessage, null);
    }

    /**
     * Demo only: starts the prepared scenario with this id. The scripted model answers this one task from the
     * scenario's script (bound to the task's own id, so visitors starting tasks at the same time cannot get each
     * other's script); everything else, the limits, the gate and the rate cap, applies exactly as for any task.
     */
    public TaskDto createScenario(long userId, String scenarioId) {
        requireEnabled();
        DemoScenarios scenarios = demoScenarios.getIfAvailable();
        ScriptedLlmClient client = scripted.getIfAvailable();
        if (!demo.enabled() || scenarios == null || client == null) {
            throw TrustProblem.notFound("Scenario");
        }
        DemoScenarios.Scenario scenario = scenarios.find(scenarioId == null ? "" : scenarioId)
                .orElseThrow(() -> TrustProblem.badRequest("Unknown scenario."));
        return createTask(userId, scenario.message(), scenario.script());
    }

    public record ScenarioDto(String id, String label, String description) {}

    /** Demo only: the prepared scenarios for the buttons. */
    public List<ScenarioDto> scenarios() {
        DemoScenarios scenarios = demoScenarios.getIfAvailable();
        if (!demo.enabled() || scenarios == null) {
            throw TrustProblem.notFound("Scenarios");
        }
        return scenarios.all().stream().map(s -> new ScenarioDto(s.id(), s.label(), s.description())).toList();
    }

    private TaskDto createTask(long userId, String rawMessage, Script scenarioScript) {
        requireEnabled();
        String message = rawMessage == null ? "" : rawMessage.strip();
        if (message.isEmpty() || message.length() > 500
                || message.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n')) {
            throw TrustProblem.badRequest("message must be 1 to 500 characters.");
        }
        Agent agent = managedAgents.findActive(userId).orElseThrow(() -> TrustProblem.conflict(
                "assistant_not_enabled", "Turn on Limely Assistant first."));
        MandateDto mandate = activeMandate(userId, agent).orElseThrow(() -> TrustProblem.conflict(
                "no_active_mandate", "Approve limits for the assistant first."));

        // A new task starts from the current cart. While a payment is unresolved that cart may still hold the lines
        // it is paying for, and the task's own payment would be refused anyway, so do not start one.
        if (unresolvedPayments.exists(userId)) {
            throw TrustProblem.conflict(UnresolvedPayments.CODE, UnresolvedPayments.MESSAGE);
        }

        Instant now = clock.instant();
        int recent = repository.countSince(userId, now.minus(RATE_WINDOW));
        if (recent >= properties.tasksPerHour()) {
            long retry = repository.oldestSince(userId, now.minus(RATE_WINDOW))
                    .map(oldest -> Math.max(1, Duration.between(now, oldest.plus(RATE_WINDOW)).toSeconds()))
                    .orElse(60L);
            throw new AssistantProblems.RateLimited(retry);
        }

        UUID id = UUID.randomUUID();
        try {
            repository.insertTask(id, userId, agent.agentId(), mandate.id(), message, now);
        } catch (DuplicateKeyException unfinished) {
            throw TrustProblem.conflict("task_in_progress", "You already have a request in progress. Finish or cancel it first.");
        }
        repository.snapshotBaseline(id, userId);
        ScriptedLlmClient bindTo = scenarioScript == null ? null : scripted.getIfAvailable();
        if (bindTo != null) {
            bindTo.bind(id.toString(), scenarioScript);
        }
        try {
            planAndStart(id, userId, agent, mandate, message);
        } finally {
            if (bindTo != null) {
                bindTo.unbind(id.toString());
            }
        }
        return dto(repository.find(id).orElseThrow());
    }

    /** INTENT: turn the message plus trusted data into a validated, immutable TaskScope. */
    private void planAndStart(UUID id, long userId, Agent agent, MandateDto mandate, String message) {
        try {
            Limits limits = new Limits(mandate.allowedCategories(), mandate.thisWeek().remainingPaise(),
                    mandate.perOrderLimitPaise());
            List<UsualItem> usual = repository.usualItems(userId);
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("mandateCategories", limits.mandateCategories());
            facts.put("remainingPaise", limits.remainingPaise());
            facts.put("perOrderLimitPaise", limits.perOrderLimitPaise());
            ObjectNode trusted = json.createObjectNode();
            trusted.putPOJO("allowedCategories", limits.mandateCategories());
            trusted.put("remainingThisWeekPaise", limits.remainingPaise());
            trusted.put("perOrderLimitPaise", limits.perOrderLimitPaise());
            var history = trusted.putArray("usualItems");
            usual.forEach(u -> history.addObject().put("slug", u.slug()).put("name", CatalogText.wrap(u.name()))
                    .put("category", u.categorySlug()).put("usualQuantity", u.usualQuantity()));
            String prompt = "User request: " + message + "\n\nTrusted data about this user: " + trusted;

            List<ToolDefinition> scopeTools = List.of(scopeTool());
            LlmResponse response = llm.call(id, new LlmRequest(Phase.INTENT, id.toString(), Prompts.INTENT,
                    List.of(Message.user(prompt)), scopeTools, facts));
            ToolCall call = scopeCall(response);
            if (call == null && !llm.forcesToolChoice()) {
                // The model cannot be forced to call submit_scope and answered in plain text. Ask once more,
                // as a normal counted call. Nothing is ever read out of the plain text.
                LlmResponse second = llm.call(id, new LlmRequest(Phase.INTENT, id.toString(), Prompts.INTENT,
                        List.of(Message.user(prompt),
                                Message.assistant(abbreviate(response.text()), List.of()),
                                Message.user(SCOPE_REMINDER)),
                        scopeTools, facts));
                call = scopeCall(second);
                if (call == null) {
                    throw new TaskScope.Invalid("The model did not submit a scope after a second try.");
                }
            }
            if (call == null) {
                throw new TaskScope.Invalid("The model did not return a plan I can check.");
            }
            // A slug is trusted only because it was sent to the model as trusted data, never because it
            // exists in the catalog.
            Set<String> trustedSlugs = usual.stream().map(UsualItem::slug).collect(Collectors.toSet());
            TaskScope.Validated validated = TaskScope.validate(call.arguments(), limits, trustedSlugs);
            TaskScope scope = validated.scope();
            repository.setScope(id, json.writeValueAsString(scope), scope.maxTotalPaise());

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("taskId", id.toString());
            payload.put("agentId", agent.agentId().toString());
            payload.put("mandateId", mandate.id().toString());
            payload.put("messageSha256", Hashing.hex(Hashing.sha256(message)));
            payload.put("scope", scopeMap(scope));
            payload.put("droppedSlugs", validated.droppedSlugs().stream().map(d -> {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", d.name());
                entry.put("slug", d.slug());
                return entry;
            }).toList());
            ledger.append(userId, "TASK_STARTED", payload);
            events.emit(id, "STARTED", Map.of("message", message, "scope", scopeMap(scope)));
            runner.start(id);
        } catch (TaskScope.Invalid invalid) {
            lifecycle.end(id, "FAILED", "I couldn't turn your request into a safe plan. " + invalid.getMessage());
        } catch (LimitReachedException reached) {
            // For example the daily budget is already spent: the task never gets a plan.
            lifecycle.stopLimit(id, reached);
        } catch (LlmTimeoutException timeout) {
            lifecycle.end(id, "FAILED", "The model took longer than " + timeout.timeoutSeconds()
                    + " seconds to answer, so I stopped");
        } catch (LlmModelNotFoundException missing) {
            lifecycle.end(id, "FAILED", missing.reason());
        } catch (LlmUnavailableException unavailable) {
            lifecycle.end(id, "FAILED", LlmUnavailableException.REASON);
        } catch (ContextWindowExceededException tooLong) {
            lifecycle.end(id, "FAILED", ContextWindowExceededException.REASON);
        } catch (LlmContextTruncatedException truncated) {
            lifecycle.end(id, "FAILED", LlmContextTruncatedException.REASON);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Assistant intent step failed for task {}: {}", id, e.getClass().getSimpleName());
            lifecycle.end(id, "FAILED", "I couldn't understand that request");
        }
    }

    private static final String SCOPE_REMINDER =
            "Your last reply was plain text. Reply only by calling submit_scope with the scope. Do not write any text.";

    private static ToolCall scopeCall(LlmResponse response) {
        return response.toolCalls() == null ? null : response.toolCalls().stream()
                .filter(c -> LlmClient.SUBMIT_SCOPE.equals(c.name())).findFirst().orElse(null);
    }

    /** Keeps a plain-text reply short enough not to eat the context window when it is sent back. */
    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 1000 ? text.substring(0, 1000) : text;
    }

    private ToolDefinition scopeTool() throws JsonProcessingException {
        return new ToolDefinition(LlmClient.SUBMIT_SCOPE, "Submit the task scope.", json.readTree("""
                {"type":"object","properties":{
                  "mode":{"type":"string","enum":["RESTOCK_USUAL","SPECIFIC_ITEMS"]},
                  "requestedItems":{"type":"array","items":{"type":"object","properties":{
                     "name":{"type":"string"},"slug":{"type":"string"},"quantity":{"type":"integer","minimum":1,"maximum":10}},
                     "required":["name"]}},
                  "allowedCategories":{"type":"array","items":{"type":"string"}},
                  "maxTotalPaise":{"type":"integer","minimum":1}},
                 "required":["mode","requestedItems","allowedCategories","maxTotalPaise"],"additionalProperties":false}"""));
    }

    private static Map<String, Object> scopeMap(TaskScope scope) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("mode", scope.mode().name());
        List<Map<String, Object>> items = new ArrayList<>();
        scope.requestedItems().forEach(i -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", i.name());
            item.put("slug", i.slug());
            item.put("quantity", i.quantity());
            items.add(item);
        });
        map.put("requestedItems", items);
        map.put("allowedCategories", scope.allowedCategories());
        map.put("maxTotalPaise", scope.maxTotalPaise());
        return map;
    }

    // ---- Read / cancel ---------------------------------------------------------------------

    public TaskDto get(long userId, UUID taskId) {
        return dto(repository.findForUser(taskId, userId).orElseThrow(() -> TrustProblem.notFound("Task")));
    }

    public TaskDto cancel(long userId, UUID taskId) {
        TaskRow task = repository.findForUser(taskId, userId).orElseThrow(() -> TrustProblem.notFound("Task"));
        if (!lifecycle.endFrom(taskId, List.of("RUNNING", "AWAITING_USER"), "CANCELLED", "You cancelled this request")) {
            throw TrustProblem.conflict("not_cancellable", "This request can no longer be cancelled ("
                    + repository.find(taskId).orElse(task).state().toLowerCase() + ").");
        }
        // A payment still waiting for the user must not stay approvable after the task is cancelled.
        if (task.attemptId() != null) {
            try {
                approvals.decline(userId, task.attemptId());
            } catch (TrustProblem alreadyDecided) {
                log.info("Assistant task {}: attempt was already decided when cancelling", taskId);
            }
        }
        return dto(repository.find(taskId).orElseThrow());
    }

    // ---- User decisions on pending additions ---------------------------------------------------

    public TaskDto approveAddition(long userId, UUID taskId, UUID additionId) {
        TaskRow task = repository.findForUser(taskId, userId).orElseThrow(() -> TrustProblem.notFound("Task"));
        AdditionRow addition = openAddition(task, additionId);
        if (!repository.decideAddition(taskId, additionId, "APPROVED", clock.instant())) {
            throw TrustProblem.conflict("already_decided", "You already answered this.");
        }
        try {
            carts.addItemForUser(userId, addition.slug(), addition.quantity());
        } catch (OutOfStockException | InvalidCartRequestException | ProductNotFoundException e) {
            // Could not be added after all: close it as skipped so the task is not stuck.
            repository.decideAddition(taskId, additionId, "DECLINED", clock.instant());
            events.emit(taskId, "STEP", Map.of("tool", "approval", "status", "warn", "kind", "INFO",
                    "text", "I couldn't add " + addition.name(), "detail", e.getMessage()));
            afterDecision(task);
            throw TrustProblem.conflict("cannot_add", e.getMessage());
        }
        // The approved units are the task's own addition, so its payment covers them.
        repository.addTaskAdded(taskId, addition.productId(), addition.quantity());
        record(userId, taskId, "PENDING_ADDITION_APPROVED", addition);
        events.emit(taskId, "STEP", Map.of("tool", "approval", "status", "ok", "kind", "ADDED",
                "text", "Added " + addition.quantity() + " × " + addition.name() + " after your OK",
                "additionId", addition.id().toString(), "slug", addition.slug(), "name", addition.name(),
                "qty", addition.quantity()));
        afterDecision(task);
        return dto(repository.find(taskId).orElseThrow());
    }

    public TaskDto declineAddition(long userId, UUID taskId, UUID additionId) {
        TaskRow task = repository.findForUser(taskId, userId).orElseThrow(() -> TrustProblem.notFound("Task"));
        AdditionRow addition = openAddition(task, additionId);
        if (!repository.decideAddition(taskId, additionId, "DECLINED", clock.instant())) {
            throw TrustProblem.conflict("already_decided", "You already answered this.");
        }
        record(userId, taskId, "PENDING_ADDITION_DECLINED", addition);
        events.emit(taskId, "STEP", Map.of("tool", "approval", "status", "ok", "kind", "INFO",
                "text", "Skipped " + addition.name() + " as you asked", "detail", ""));
        afterDecision(task);
        return dto(repository.find(taskId).orElseThrow());
    }

    private AdditionRow openAddition(TaskRow task, UUID additionId) {
        if (AssistantRepository.TERMINAL.contains(task.state())) {
            throw TrustProblem.conflict("task_finished", "This request has already finished.");
        }
        return repository.addition(task.id(), additionId).orElseThrow(() -> TrustProblem.notFound("Addition"));
    }

    private void record(long userId, UUID taskId, String type, AdditionRow addition) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", taskId.toString());
        payload.put("additionId", addition.id().toString());
        payload.put("productSlug", addition.slug());
        payload.put("quantity", addition.quantity());
        ledger.append(userId, type, payload);
    }

    /** Once nothing is waiting, the task continues (a no-op unless it was waiting for exactly this). */
    private void afterDecision(TaskRow task) {
        if (repository.countPending(task.id()) == 0) {
            runner.resumeAsync(task.id());
        }
    }

    // ---- DTO -----------------------------------------------------------------------------------

    TaskDto dto(TaskRow task) {
        JsonNode scope = null;
        if (task.scopeJson() != null) {
            try {
                scope = json.readTree(task.scopeJson());
            } catch (JsonProcessingException ignored) {
                // leave null
            }
        }
        List<AdditionDto> additions = repository.additions(task.id()).stream()
                .map(a -> new AdditionDto(a.id(), a.slug(), a.name(), a.quantity(), a.pricePaise(), a.sellerName(),
                        a.state(), a.reason())).toList();
        LimitDto limit = task.limitKind() == null ? null : new LimitDto(task.limitKind(), task.limitValue(),
                task.limitObserved(), LimitReachedException.Limit.valueOf(task.limitKind()).unit());
        return new TaskDto(task.id(), task.state(), task.message(), scope, lifecycle.currentSummary(task),
                task.failReason(), task.attemptId(), lifecycle.paymentView(task), additions, new UsageDto(task.inputTokens(), task.outputTokens(),
                task.costMicroUsd(), costs.inr(task.costMicroUsd())), task.createdAt(), limit);
    }
}
