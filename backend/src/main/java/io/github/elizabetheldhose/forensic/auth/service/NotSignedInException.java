package io.github.elizabetheldhose.forensic.auth.service;

/** 401: no signed-in session. */
public class NotSignedInException extends RuntimeException {
    public NotSignedInException() {
        super("Sign in to continue.");
    }
}
