package io.github.elizabetheldhose.forensic.trust;

import org.springframework.http.HttpStatus;

/**
 * An InstantTrust request that cannot be served, rendered as RFC 7807 problem+json by
 * {@code TrustExceptionHandler}. {@code code} is a stable machine-readable reason.
 */
public class TrustProblem extends RuntimeException {
    private final HttpStatus status;
    private final String title;
    private final String code;

    public TrustProblem(HttpStatus status, String title, String code, String detail) {
        super(detail);
        this.status = status;
        this.title = title;
        this.code = code;
    }

    public static TrustProblem badRequest(String detail) {
        return new TrustProblem(HttpStatus.BAD_REQUEST, "Invalid request", "invalid_request", detail);
    }

    public static TrustProblem notFound(String what) {
        return new TrustProblem(HttpStatus.NOT_FOUND, "Not found", "not_found", what + " was not found.");
    }

    public static TrustProblem conflict(String code, String detail) {
        return new TrustProblem(HttpStatus.CONFLICT, "Conflict", code, detail);
    }

    public static TrustProblem unauthorizedAgent(String code, String detail) {
        return new TrustProblem(HttpStatus.UNAUTHORIZED, "Agent not authenticated", code, detail);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getTitle() {
        return title;
    }

    public String getCode() {
        return code;
    }
}
