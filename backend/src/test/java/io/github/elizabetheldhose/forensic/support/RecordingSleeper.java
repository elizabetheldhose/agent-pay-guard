package io.github.elizabetheldhose.forensic.support;

import io.github.elizabetheldhose.forensic.assistant.task.Sleeper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Retry backoff for tests: no real waiting. It records each wait and moves the pinned test clock forward by it,
 * so the wait still counts toward a task's active running time, as it would in production.
 */
public class RecordingSleeper extends Sleeper {
    private final MutableClock clock;
    private final List<Duration> waits = Collections.synchronizedList(new ArrayList<>());

    public RecordingSleeper(MutableClock clock) {
        this.clock = clock;
    }

    @Override
    public void sleep(Duration duration) {
        waits.add(duration);
        clock.set(clock.instant().plus(duration));
    }

    public List<Duration> waits() {
        synchronized (waits) {
            return new ArrayList<>(waits);
        }
    }

    public void reset() {
        waits.clear();
    }
}
