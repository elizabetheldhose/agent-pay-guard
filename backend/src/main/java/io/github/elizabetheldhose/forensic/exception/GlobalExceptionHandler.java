package io.github.elizabetheldhose.forensic.exception;

import io.github.elizabetheldhose.forensic.dto.ApiErrorResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;

import java.util.stream.Collectors;

/**
 * Centralised exception → HTTP response mapping.
 * Stack traces are never exposed to callers (see security policy section 10).
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));

        log.warn("Validation failure: {}", detail);
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(400, "Bad Request", detail));
    }

    @ExceptionHandler(PresignedUrlGenerationException.class)
    public ResponseEntity<ApiErrorResponse> handlePresignError(PresignedUrlGenerationException ex) {
        log.error("Pre-signed URL generation failed", ex);
        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(ApiErrorResponse.of(502, "Bad Gateway",
                        "Unable to generate upload URL. Please try again later."));
    }

    @ExceptionHandler(ForensicSearchException.class)
    public ResponseEntity<ApiErrorResponse> handleSearchError(ForensicSearchException ex) {
        log.error("OpenSearch query failed", ex);
        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(ApiErrorResponse.of(502, "Bad Gateway",
                        "Unable to complete forensic search. Please try again later."));
    }

    @ExceptionHandler(ForensicChatException.class)
    public ResponseEntity<ApiErrorResponse> handleChatError(ForensicChatException ex) {
        log.error("Bedrock RAG stream failed", ex);
        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(ApiErrorResponse.of(502, "Bad Gateway",
                        "Unable to complete forensic analysis. Please try again later."));
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<ApiErrorResponse> handleAsyncTimeout(AsyncRequestTimeoutException ex) {
        log.warn("Chat stream timed out", ex);
        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiErrorResponse.of(503, "Service Unavailable",
                        "Analysis stream timed out. Please try again later."));
    }

    /** A route that does not exist is a 404, not an "unexpected error" (for example the OTP routes under the demo profile). */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNoRoute(org.springframework.web.servlet.resource.NoResourceFoundException ex) {
        return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(404, "Not Found", "No such resource."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleGeneric(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiErrorResponse.of(500, "Internal Server Error",
                        "An unexpected error occurred."));
    }
}
