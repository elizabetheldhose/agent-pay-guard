package io.github.elizabetheldhose.forensic.auth.otp;

import lombok.Getter;

/**
 * 400: wrong, expired or already used code. The message is the same in every case.
 * {@code attemptsRemaining} is set only when a live code was compared and did not match.
 */
@Getter
public class InvalidOtpException extends RuntimeException {
    private final Integer attemptsRemaining;

    public InvalidOtpException(Integer attemptsRemaining) {
        super("That code didn't work. Check it and try again, or request a new one.");
        this.attemptsRemaining = attemptsRemaining;
    }
}
