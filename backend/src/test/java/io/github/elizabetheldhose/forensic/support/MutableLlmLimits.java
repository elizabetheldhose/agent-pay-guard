package io.github.elizabetheldhose.forensic.support;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import io.github.elizabetheldhose.forensic.assistant.task.LlmLimits;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The assistant's safety caps as configured, until a test changes one; {@link #reset} restores them before every
 * test. This avoids a new Spring context (and its own database pool) for each value a test wants to try.
 * Reading the real configuration is covered by LlmLimitsTest.
 */
public class MutableLlmLimits extends LlmLimits {
    private final AtomicReference<Caps> override = new AtomicReference<>();

    public MutableLlmLimits(AssistantProperties properties) {
        super(properties);
    }

    @Override
    public Caps caps() {
        Caps changed = override.get();
        return changed != null ? changed : super.caps();
    }

    private final AtomicReference<Long> guardOverride = new AtomicReference<>();

    @Override
    public java.util.OptionalLong contextGuardTokens() {
        Long changed = guardOverride.get();
        return changed != null ? java.util.OptionalLong.of(changed) : super.contextGuardTokens();
    }

    /** Only meaningful while the provider is ollama (the guard is off for the others, as configured). */
    public void contextGuardTokens(long value) {
        guardOverride.set(value);
    }

    public void reset() {
        override.set(null);
        guardOverride.set(null);
    }

    public void maxCalls(int value) {
        Caps c = caps();
        override.set(new Caps(value, c.maxTotalTokens(), c.maxDuration(), c.maxPaymentRequests(), c.callTimeout(),
                c.retryBaseDelay(), c.retryMaxDelay()));
    }

    public void maxTotalTokens(long value) {
        Caps c = caps();
        override.set(new Caps(c.maxCalls(), value, c.maxDuration(), c.maxPaymentRequests(), c.callTimeout(),
                c.retryBaseDelay(), c.retryMaxDelay()));
    }

    public void callTimeout(Duration value) {
        Caps c = caps();
        override.set(new Caps(c.maxCalls(), c.maxTotalTokens(), c.maxDuration(), c.maxPaymentRequests(), value,
                c.retryBaseDelay(), c.retryMaxDelay()));
    }
}
