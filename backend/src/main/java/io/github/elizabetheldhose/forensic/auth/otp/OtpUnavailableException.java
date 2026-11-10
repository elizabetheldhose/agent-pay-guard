package io.github.elizabetheldhose.forensic.auth.otp;

/** 503: OTP state (Redis) or delivery is unavailable. Sign-in fails closed. */
public class OtpUnavailableException extends RuntimeException {
    public OtpUnavailableException(Throwable cause) {
        super("Sign-in is temporarily unavailable. Please try again shortly.", cause);
    }
}
