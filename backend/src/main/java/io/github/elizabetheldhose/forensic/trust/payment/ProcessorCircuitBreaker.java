package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * A small in-memory circuit breaker for NEW charges. After {@code threshold} consecutive
 * timeouts/5xx from the processor it opens for {@code openFor}; while open no new charge is started
 * (status queries continue; a re-send after NOT_FOUND is held back). When the time has passed it closes
 * and counting starts again. It is per application instance and uses the injected clock.
 */
@Component
public class ProcessorCircuitBreaker {
    private final int threshold;
    private final Duration openFor;
    private final Clock clock;

    private int consecutiveFailures;
    private Instant openUntil;

    @Autowired
    public ProcessorCircuitBreaker(PaymentProperties properties, Clock clock) {
        this(properties.executor().breakerThreshold(), properties.executor().breakerOpenFor(), clock);
    }

    public ProcessorCircuitBreaker(int threshold, Duration openFor, Clock clock) {
        this.threshold = threshold;
        this.openFor = openFor;
        this.clock = clock;
    }

    /** True if a new charge may start. Closes the breaker once its pause is over. */
    public synchronized boolean chargesAllowed() {
        if (openUntil == null) {
            return true;
        }
        if (clock.instant().isBefore(openUntil)) {
            return false;
        }
        openUntil = null;
        consecutiveFailures = 0;
        return true;
    }

    /** @param failure true for a timeout, connection error or 5xx */
    public synchronized void record(boolean failure) {
        if (openUntil != null) {
            return; // already open; the pause is not extended by calls that were already in flight
        }
        if (!failure) {
            consecutiveFailures = 0;
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= threshold) {
            openUntil = clock.instant().plus(openFor);
        }
    }

    /** Closes the breaker and forgets the failure count (tests, and an operator restarting payments). */
    public synchronized void reset() {
        consecutiveFailures = 0;
        openUntil = null;
    }

    /** When the pause ends, or null while the breaker is closed. */
    public synchronized Instant openUntil() {
        return openUntil;
    }
}
