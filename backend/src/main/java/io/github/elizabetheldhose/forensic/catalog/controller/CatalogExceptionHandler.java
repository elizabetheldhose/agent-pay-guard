package io.github.elizabetheldhose.forensic.catalog.controller;

import io.github.elizabetheldhose.forensic.catalog.exception.InvalidCatalogQueryException;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(basePackageClasses = CatalogController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CatalogExceptionHandler {
    @ExceptionHandler(ProductNotFoundException.class)
    public ResponseEntity<ProblemDetail> notFound(ProductNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "Product not found", exception.getMessage());
    }

    @ExceptionHandler({InvalidCatalogQueryException.class, ConstraintViolationException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> badRequest(Exception exception) {
        String detail = exception instanceof ConstraintViolationException violation
                ? violation.getConstraintViolations().stream()
                    .map(item -> item.getMessage()).sorted().findFirst().orElse("Invalid query parameter.")
                : exception.getMessage();
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", detail);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
