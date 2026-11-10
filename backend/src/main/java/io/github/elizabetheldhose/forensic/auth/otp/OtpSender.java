package io.github.elizabetheldhose.forensic.auth.otp;

/**
 * Delivers a sign-in code. There is deliberately no default implementation: outside the
 * {@code dev} profile the application refuses to start until a real sender bean exists
 * (fail closed), instead of silently not sending or logging codes.
 */
public interface OtpSender {
    /**
     * @param phoneE164 validated Indian mobile number
     * @param code      six-digit code; implementations must not log it (except {@link ConsoleOtpSender})
     */
    void send(String phoneE164, String code);
}
