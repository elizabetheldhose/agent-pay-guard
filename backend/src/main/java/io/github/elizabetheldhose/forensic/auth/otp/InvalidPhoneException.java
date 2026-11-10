package io.github.elizabetheldhose.forensic.auth.otp;

/** 400: not an Indian mobile number in E.164 form. */
public class InvalidPhoneException extends RuntimeException {
    public InvalidPhoneException() {
        super("Enter a valid Indian mobile number.");
    }
}
