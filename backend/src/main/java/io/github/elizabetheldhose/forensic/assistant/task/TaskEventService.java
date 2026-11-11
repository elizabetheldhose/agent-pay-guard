package io.github.elizabetheldhose.forensic.assistant.task;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.EventRow;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** Stores a task event, then pushes it to live SSE streams. */
@Service
public class TaskEventService {
    private final AssistantRepository repository;
    private final SseHub hub;
    private final ObjectMapper json;
    private final Clock clock;

    public TaskEventService(AssistantRepository repository, SseHub hub, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.hub = hub;
        this.json = json;
        this.clock = clock;
    }

    public void emit(UUID taskId, String type, Map<String, ?> data) {
        String body;
        try {
            body = json.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        EventRow row = repository.appendEvent(taskId, type, body, clock.instant());
        hub.publish(row);
    }
}
