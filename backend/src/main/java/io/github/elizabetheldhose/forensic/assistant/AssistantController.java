package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.assistant.agent.ManagedAgentService;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository;
import io.github.elizabetheldhose.forensic.assistant.task.SseHub;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.CreateTaskRequest;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.EnableDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.StatusDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskDtos.TaskDto;
import io.github.elizabetheldhose.forensic.assistant.task.TaskService;
import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

/**
 * The Limely Assistant API for the signed-in shopper (session cookie + Origin check). There is no
 * endpoint here that approves a payment, changes limits or keys, or reads another user's data;
 * a task id that is not the caller's is a plain 404.
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private final ShopperSessionService sessions;
    private final AssistantProperties properties;
    private final ManagedAgentService managedAgents;
    private final TaskService tasks;
    private final AssistantRepository repository;
    private final SseHub hub;

    public record ScenarioRequest(String scenarioId) {}

    public AssistantController(ShopperSessionService sessions, AssistantProperties properties,
                               ManagedAgentService managedAgents, TaskService tasks, AssistantRepository repository,
                               SseHub hub) {
        this.sessions = sessions;
        this.properties = properties;
        this.managedAgents = managedAgents;
        this.tasks = tasks;
        this.repository = repository;
        this.hub = hub;
    }

    @PostMapping("/enable")
    public ResponseEntity<EnableDto> enable(HttpServletRequest request) {
        long userId = userId(request);
        tasks.requireEnabled();
        Agent agent = managedAgents.enable(userId);
        return ok(new EnableDto(agent.agentId(), agent.name(), agent.status()));
    }

    @GetMapping("/status")
    public ResponseEntity<StatusDto> status(HttpServletRequest request) {
        return ok(tasks.status(userId(request)));
    }

    @PostMapping("/tasks")
    public ResponseEntity<TaskDto> create(@RequestBody CreateTaskRequest body, HttpServletRequest request) {
        return created(tasks.create(userId(request), body.message()));
    }

    /** Demo only (404 elsewhere): starts one of the prepared scenarios. There is no free-text task in the demo. */
    @PostMapping("/tasks/scenario")
    public ResponseEntity<TaskDto> scenario(@RequestBody ScenarioRequest body, HttpServletRequest request) {
        long userId = userId(request);
        return created(tasks.createScenario(userId, body == null ? null : body.scenarioId()));
    }

    /** Demo only (404 elsewhere): the prepared scenarios, in the order their buttons appear. */
    @GetMapping("/scenarios")
    public ResponseEntity<java.util.List<TaskService.ScenarioDto>> scenarios(HttpServletRequest request) {
        userId(request);
        return ok(tasks.scenarios());
    }

    /** Dev only (404 elsewhere): the scripted demo, so the whole flow can be shown without a model. */
    @PostMapping("/tasks/dev-demo")
    public ResponseEntity<TaskDto> demo(HttpServletRequest request) {
        return created(tasks.createDemo(userId(request)));
    }

    @GetMapping("/tasks/{id}")
    public ResponseEntity<TaskDto> get(@PathVariable UUID id, HttpServletRequest request) {
        return ok(tasks.get(userId(request), id));
    }

    @PostMapping("/tasks/{id}/cancel")
    public ResponseEntity<TaskDto> cancel(@PathVariable UUID id, HttpServletRequest request) {
        return ok(tasks.cancel(userId(request), id));
    }

    @PostMapping("/tasks/{id}/additions/{additionId}/approve")
    public ResponseEntity<TaskDto> approve(@PathVariable UUID id, @PathVariable UUID additionId,
                                           HttpServletRequest request) {
        return ok(tasks.approveAddition(userId(request), id, additionId));
    }

    @PostMapping("/tasks/{id}/additions/{additionId}/decline")
    public ResponseEntity<TaskDto> decline(@PathVariable UUID id, @PathVariable UUID additionId,
                                           HttpServletRequest request) {
        return ok(tasks.declineAddition(userId(request), id, additionId));
    }

    /** Stored events replay first (honouring Last-Event-ID), then live ones; the stream ends with the task. */
    @GetMapping(value = "/tasks/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable UUID id,
                             @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                             HttpServletRequest request) {
        long userId = userId(request);
        repository.findForUser(id, userId).orElseThrow(() -> TrustProblem.notFound("Task"));
        int last = 0;
        if (lastEventId != null) {
            try {
                last = Math.max(0, Integer.parseInt(lastEventId.trim()));
            } catch (NumberFormatException ignored) {
                last = 0;
            }
        }
        return hub.subscribe(id, last);
    }

    private long userId(HttpServletRequest request) {
        return sessions.lookup(request).userId().orElseThrow(NotSignedInException::new);
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static <T> ResponseEntity<T> created(T body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(body);
    }
}
