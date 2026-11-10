package io.github.elizabetheldhose.forensic.auth.otp;

import lombok.Getter;

/** 429: the phone is locked, in cooldown, or over a send limit. */
@Getter
public class OtpRateLimitedException extends RuntimeException {
    public static final String LOCKED = "otp_locked";
    public static final String COOLDOWN = "otp_cooldown";
    public static final String RATE_LIMITED = "otp_rate_limited";

    private final String code;
    private final long retryAfterSeconds;

    public OtpRateLimitedException(String code, long retryAfterSeconds, String detail) {
        super(detail);
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
