package io.github.elizabetheldhose.forensic.support;

import io.github.elizabetheldhose.forensic.trust.payment.ManualResolveSwitch;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentProperties;

/** The configured value (false) until a test turns the resolve path on; {@link #reset} restores it before every test. */
public class MutableManualResolveSwitch extends ManualResolveSwitch {
    private volatile Boolean override;

    public MutableManualResolveSwitch(PaymentProperties properties) {
        super(properties);
    }

    @Override
    public boolean enabled() {
        Boolean changed = override;
        return changed != null ? changed : super.enabled();
    }

    public void enable() {
        override = true;
    }

    public void reset() {
        override = null;
    }
}
