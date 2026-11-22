package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.assistant.task.AssistantRepository.EventRow;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Live delivery of stored task events over SSE. Every event is stored first (that is what a reload
 * replays); this only pushes it to open streams. Each stream remembers the last sequence number it
 * sent, so a replay racing a live push never sends an event twice or out of order.
 */
@Component
public class SseHub {
    static final Set<String> TERMINAL = Set.of("DONE", "FAILED", "CANCELLED", "STOPPED_LIMIT");

    private final AssistantRepository repository;
    private final Map<UUID, Set<Subscriber>> subscribers = new ConcurrentHashMap<>();

    public SseHub(AssistantRepository repository) {
        this.repository = repository;
    }

    private static final class Subscriber {
        final SseEmitter emitter = new SseEmitter(0L);
        int lastSent;
        boolean closed;

        synchronized void send(EventRow event) {
            if (closed || event.seq() <= lastSent) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().id(String.valueOf(event.seq())).name(event.type())
                        .data(event.dataJson(), MediaType.TEXT_PLAIN));
                lastSent = event.seq();
                if (TERMINAL.contains(event.type())) {
                    close();
                }
            } catch (IOException | IllegalStateException gone) {
                closed = true;
            }
        }

        synchronized void close() {
            if (!closed) {
                closed = true;
                emitter.complete();
            }
        }

        synchronized void ping() {
            if (!closed) {
                try {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                } catch (IOException | IllegalStateException gone) {
                    closed = true;
                }
            }
        }
    }

    /** Replays stored events after {@code lastEventId}, then streams live ones until a terminal event. */
    public SseEmitter subscribe(UUID taskId, int lastEventId) {
        Subscriber subscriber = new Subscriber();
        subscriber.lastSent = Math.max(0, lastEventId);
        Set<Subscriber> set = subscribers.computeIfAbsent(taskId, id -> new CopyOnWriteArraySet<>());
        set.add(subscriber);
        Runnable cleanup = () -> {
            set.remove(subscriber);
            subscriber.closed = true;
        };
        subscriber.emitter.onCompletion(cleanup);
        subscriber.emitter.onTimeout(cleanup);
        subscriber.emitter.onError(e -> cleanup.run());

        List<EventRow> stored = repository.events(taskId, subscriber.lastSent);
        stored.forEach(subscriber::send);
        // Subscribed after the task finished and the client already has everything: end the stream.
        if (repository.find(taskId).map(t -> AssistantRepository.TERMINAL.contains(t.state())).orElse(true)
                && repository.events(taskId, subscriber.lastSent).isEmpty()) {
            subscriber.close();
        }
        return subscriber.emitter;
    }

    void publish(EventRow event) {
        Set<Subscriber> set = subscribers.get(event.taskId());
        if (set != null) {
            set.forEach(s -> s.send(event));
        }
    }

    @Scheduled(fixedDelay = 15_000)
    void heartbeat() {
        subscribers.values().forEach(set -> set.forEach(Subscriber::ping));
    }
}
