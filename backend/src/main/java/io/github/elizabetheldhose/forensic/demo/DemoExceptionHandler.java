package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** RFC 7807 problems for the demo API. */
@RestControllerAdvice(basePackageClasses = DemoController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DemoExceptionHandler {

    @ExceptionHandler(TrustProblem.class)
    public ResponseEntity<ProblemDetail> problem(TrustProblem problem) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(problem.getStatus(), problem.getMessage());
        body.setTitle(problem.getTitle());
        body.setProperty("code", problem.getCode());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (problem instanceof DemoProblems.RateLimited limited) {
            body.setProperty("retryAfterSeconds", limited.getRetryAfterSeconds());
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(limited.getRetryAfterSeconds()));
        }
        return response.body(body);
    }
}
