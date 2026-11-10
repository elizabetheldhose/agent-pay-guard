package io.github.elizabetheldhose.forensic.support;

import io.github.elizabetheldhose.forensic.auth.otp.OtpSender;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Test double: remembers the last code per phone instead of sending it. */
public class CapturingOtpSender implements OtpSender {
    private final Map<String, String> lastCode = new ConcurrentHashMap<>();
    private final AtomicInteger sends = new AtomicInteger();

    @Override
    public void send(String phoneE164, String code) {
        lastCode.put(phoneE164, code);
        sends.incrementAndGet();
    }

    public Optional<String> lastCode(String phone) {
        return Optional.ofNullable(lastCode.get(phone));
    }

    public int sendCount() {
        return sends.get();
    }

    public void reset() {
        lastCode.clear();
        sends.set(0);
    }
}
