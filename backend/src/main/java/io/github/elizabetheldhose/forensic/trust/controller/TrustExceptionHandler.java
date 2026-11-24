package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.payment.UnresolvedPayments;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** RFC 7807 problems for the InstantTrust API, scoped to this package. */
@Slf4j
@RestControllerAdvice(basePackageClasses = TrustUserController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TrustExceptionHandler {

    @ExceptionHandler(TrustProblem.class)
    public ResponseEntity<ProblemDetail> trust(TrustProblem problem) {
        ResponseEntity<ProblemDetail> response = problem(problem.getStatus(), problem.getTitle(), problem.getMessage());
        response.getBody().setProperty("code", problem.getCode());
        return response;
    }

    @ExceptionHandler(NotSignedInException.class)
    public ResponseEntity<ProblemDetail> notSignedIn(NotSignedInException exception) {
        return problem(HttpStatus.UNAUTHORIZED, "Not signed in", "Sign in to manage your limits.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException exception) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", "Request body is missing or is not valid JSON.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> mediaType(HttpMediaTypeNotSupportedException exception) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
                "Send the request body as application/json.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> badPath(MethodArgumentTypeMismatchException exception) {
        return problem(HttpStatus.NOT_FOUND, "Not found", "No such item.");
    }

    /** A race tripped a constraint (e.g. the approved-snapshot backstop). Safe to retry. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> writeRace(DataIntegrityViolationException exception) {
        if (UnresolvedPayments.isViolation(exception)) {
            ResponseEntity<ProblemDetail> response = problem(HttpStatus.CONFLICT, "Conflict", UnresolvedPayments.MESSAGE);
            response.getBody().setProperty("code", UnresolvedPayments.CODE);
            return response;
        }
        log.warn("Trust write rejected by the database: {}",
                exception.getMostSpecificCause().getClass().getSimpleName());
        return problem(HttpStatus.CONFLICT, "Please try again", "Something changed while this was saved. Try again.");
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
