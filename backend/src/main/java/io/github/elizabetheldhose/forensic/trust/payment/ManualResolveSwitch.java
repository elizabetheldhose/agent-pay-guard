package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.stereotype.Component;

/**
 * Whether the dev-only resolve path is on ({@code limely.payments.manual-resolve.enabled}, default false; the dev
 * profile turns it on). Read on every call, so tests can switch it for their own duration without a new Spring
 * context (see {@code MutableManualResolveSwitch}).
 */
@Component
public class ManualResolveSwitch {
    private final PaymentProperties properties;

    public ManualResolveSwitch(PaymentProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.manualResolve().enabled();
    }
}
