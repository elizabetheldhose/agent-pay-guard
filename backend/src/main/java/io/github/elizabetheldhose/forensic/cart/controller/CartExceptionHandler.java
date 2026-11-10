package io.github.elizabetheldhose.forensic.cart.controller;

import io.github.elizabetheldhose.forensic.cart.exception.CartItemNotFoundException;
import io.github.elizabetheldhose.forensic.cart.exception.CartVersionConflictException;
import io.github.elizabetheldhose.forensic.cart.exception.InvalidCartRequestException;
import io.github.elizabetheldhose.forensic.cart.exception.OutOfStockException;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Objects;

/**
 * RFC 7807 problem responses for the cart API. Scoped to this package so the investigator's
 * global error format is unchanged.
 */
@Slf4j
@RestControllerAdvice(basePackageClasses = CartController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CartExceptionHandler {

    @ExceptionHandler(ProductNotFoundException.class)
    public ResponseEntity<ProblemDetail> productNotFound(ProductNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "Product not found", exception.getMessage());
    }

    @ExceptionHandler(CartItemNotFoundException.class)
    public ResponseEntity<ProblemDetail> itemNotFound(CartItemNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "Item not in cart", exception.getMessage());
    }

    @ExceptionHandler(CartVersionConflictException.class)
    public ResponseEntity<ProblemDetail> conflict(CartVersionConflictException exception) {
        ResponseEntity<ProblemDetail> response = problem(HttpStatus.CONFLICT, "Cart changed", exception.getMessage());
        Objects.requireNonNull(response.getBody()).setProperty("currentVersion", exception.getCurrentVersion());
        return response;
    }

    @ExceptionHandler(OutOfStockException.class)
    public ResponseEntity<ProblemDetail> outOfStock(OutOfStockException exception) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Out of stock", exception.getMessage());
    }

    /**
     * Safety net: the SQL is written so constraints are not hit, but if a race still trips one
     * the client gets a retryable 409 rather than a 500. Lock failures (deadlocks) are deliberately
     * not mapped: the lock order makes them impossible, so one surfacing as a 500 is a real bug.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> writeRace(DataIntegrityViolationException exception) {
        log.warn("Cart write rejected by the database", exception);
        return problem(HttpStatus.CONFLICT, "Cart changed",
                "The cart changed while this update was applied. Reload the cart and try again.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> invalidBody(MethodArgumentNotValidException exception) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getDefaultMessage()).filter(Objects::nonNull).sorted().findFirst()
                .orElse("Invalid request body.");
        return badRequest(detail);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> invalidParameter(ConstraintViolationException exception) {
        String detail = exception.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage).sorted().findFirst().orElse("Invalid request.");
        return badRequest(detail);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ProblemDetail> invalidMethodArgument(HandlerMethodValidationException exception) {
        String detail = exception.getAllErrors().stream()
                .map(MessageSourceResolvable::getDefaultMessage).filter(Objects::nonNull).sorted().findFirst()
                .orElse("Invalid request.");
        return badRequest(detail);
    }

    @ExceptionHandler(InvalidCartRequestException.class)
    public ResponseEntity<ProblemDetail> invalidCartRequest(InvalidCartRequestException exception) {
        return badRequest(exception.getMessage());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> missingParameter(MissingServletRequestParameterException exception) {
        return badRequest(exception.getParameterName() + " is required.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> typeMismatch(MethodArgumentTypeMismatchException exception) {
        return badRequest(exception.getName() + " has an invalid value.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException exception) {
        return badRequest("Request body is missing or is not valid JSON.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException exception) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type",
                "Send the request body as application/json.");
    }

    private ResponseEntity<ProblemDetail> badRequest(String detail) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", detail);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
