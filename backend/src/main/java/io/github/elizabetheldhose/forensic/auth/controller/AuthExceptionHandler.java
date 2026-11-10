package io.github.elizabetheldhose.forensic.auth.controller;

import io.github.elizabetheldhose.forensic.auth.otp.InvalidOtpException;
import io.github.elizabetheldhose.forensic.auth.otp.InvalidPhoneException;
import io.github.elizabetheldhose.forensic.auth.otp.OtpRateLimitedException;
import io.github.elizabetheldhose.forensic.auth.otp.OtpUnavailableException;
import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Objects;

/**
 * RFC 7807 problems for the auth and profile API, scoped to this package. Rejected values
 * (phones, codes) are never echoed or logged.
 */
@Slf4j
@RestControllerAdvice(basePackageClasses = AuthController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuthExceptionHandler {

    @ExceptionHandler(OtpRateLimitedException.class)
    public ResponseEntity<ProblemDetail> rateLimited(OtpRateLimitedException exception) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, exception.getMessage());
        body.setTitle("Too many requests");
        body.setProperty("code", exception.getCode());
        body.setProperty("retryAfterSeconds", exception.getRetryAfterSeconds());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(exception.getRetryAfterSeconds()))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    @ExceptionHandler(InvalidOtpException.class)
    public ResponseEntity<ProblemDetail> invalidCode(InvalidOtpException exception) {
        ResponseEntity<ProblemDetail> response = problem(HttpStatus.BAD_REQUEST, "Invalid code", exception.getMessage());
        if (exception.getAttemptsRemaining() != null) {
            Objects.requireNonNull(response.getBody()).setProperty("attemptsRemaining", exception.getAttemptsRemaining());
        }
        return response;
    }

    @ExceptionHandler(InvalidPhoneException.class)
    public ResponseEntity<ProblemDetail> invalidPhone(InvalidPhoneException exception) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", exception.getMessage());
    }

    @ExceptionHandler(OtpUnavailableException.class)
    public ResponseEntity<ProblemDetail> unavailable(OtpUnavailableException exception) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Sign-in unavailable", exception.getMessage());
    }

    @ExceptionHandler(NotSignedInException.class)
    public ResponseEntity<ProblemDetail> notSignedIn(NotSignedInException exception) {
        return problem(HttpStatus.UNAUTHORIZED, "Not signed in", exception.getMessage());
    }

    /** Two sign-ins of one user racing to create the user cart; safe to retry. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> writeRace(DataIntegrityViolationException exception) {
        log.warn("Sign-in write rejected by the database: {}", exception.getMostSpecificCause().getClass().getSimpleName());
        return problem(HttpStatus.CONFLICT, "Please try again",
                "Your account changed while signing in. Please try again.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> invalidBody(MethodArgumentNotValidException exception) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getDefaultMessage()).filter(Objects::nonNull).sorted().findFirst()
                .orElse("Invalid request body.");
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", detail);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException exception) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", "Request body is missing or is not valid JSON.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException exception) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
                "Send the request body as application/json.");
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
