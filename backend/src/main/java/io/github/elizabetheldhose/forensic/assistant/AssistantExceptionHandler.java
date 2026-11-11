package io.github.elizabetheldhose.forensic.assistant;

import io.github.elizabetheldhose.forensic.assistant.task.AssistantProblems;
import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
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
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** RFC 7807 problems for the assistant API. */
@Slf4j
@RestControllerAdvice(basePackageClasses = AssistantController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AssistantExceptionHandler {

    @ExceptionHandler(TrustProblem.class)
    public ResponseEntity<ProblemDetail> problem(TrustProblem problem) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(problem.getStatus(), problem.getMessage());
        body.setTitle(problem.getTitle());
        body.setProperty("code", problem.getCode());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (problem instanceof AssistantProblems.RateLimited limited) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(limited.getRetryAfterSeconds()));
        }
        return response.body(body);
    }

    @ExceptionHandler(NotSignedInException.class)
    public ResponseEntity<ProblemDetail> notSignedIn(NotSignedInException exception) {
        return plain(HttpStatus.UNAUTHORIZED, "Not signed in", "Sign in to use the assistant.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException exception) {
        return plain(HttpStatus.BAD_REQUEST, "Invalid request", "Request body is missing or is not valid JSON.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> mediaType(HttpMediaTypeNotSupportedException exception) {
        return plain(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
                "Send the request body as application/json.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> badPath(MethodArgumentTypeMismatchException exception) {
        return plain(HttpStatus.NOT_FOUND, "Not found", "No such item.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> race(DataIntegrityViolationException exception) {
        log.warn("Assistant write rejected by the database: {}",
                exception.getMostSpecificCause().getClass().getSimpleName());
        return plain(HttpStatus.CONFLICT, "Please try again", "Something changed while this was saved. Try again.");
    }

    private static ResponseEntity<ProblemDetail> plain(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
