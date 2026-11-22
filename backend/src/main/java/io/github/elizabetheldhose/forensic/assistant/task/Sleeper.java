package io.github.elizabetheldhose.forensic.assistant.task;

import org.springframework.stereotype.Component;

import java.time.Duration;

/** Waits between retries. A seam so tests can skip the wait and move their clock instead. */
@Component
public class Sleeper {
    public void sleep(Duration duration) throws InterruptedException {
        Thread.sleep(duration);
    }
}
