// EXCEPTIONS: converts API failures into the common {code, message, details} response shape.
package com.neueda.leap.exception;

import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    // Duplicate username/email -> 409, wrong login -> 401, not allowed -> 403, unknown user -> 404
    @ExceptionHandler(UserException.class)
    public ResponseEntity<ApiErrorResponse> handleUser(UserException ex) {
        HttpStatus status = switch (ex.getType()) {
            case USERNAME_TAKEN, EMAIL_TAKEN -> HttpStatus.CONFLICT;
            case BAD_CREDENTIALS -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
        };
        String code = switch (ex.getType()) {
            case USERNAME_TAKEN -> "USERNAME_TAKEN";
            case EMAIL_TAKEN -> "EMAIL_TAKEN";
            case BAD_CREDENTIALS -> "BAD_CREDENTIALS";
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "USER_NOT_FOUND";
            case INVALID_REQUEST -> "INVALID_REQUEST";
        };
        return ResponseEntity.status(status).body(ApiErrorResponse.of(code, ex.getMessage()));
    }

    // Bad or unknown stock symbol/range -> 400 or 404 with a stable code
    @ExceptionHandler(StockException.class)
    public ResponseEntity<ApiErrorResponse> handleStock(StockException ex) {
        return ResponseEntity.status(ex.getStatus()).body(
                ApiErrorResponse.withDetails(ex.getCode().name(), ex.getMessage(), ex.getDetails()));
    }

    // Invalid request body (e.g. short password, bad email) -> 400
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .findFirst().orElse("Invalid request");
        return ResponseEntity.badRequest().body(ApiErrorResponse.of("VALIDATION_ERROR", message));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
                .findFirst().orElse("Invalid request");
        return ResponseEntity.badRequest().body(ApiErrorResponse.of("VALIDATION_ERROR", message));
    }

        @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ApiErrorResponse> handleMalformedRequest(Exception ex) {
        return ResponseEntity.badRequest().body(
                ApiErrorResponse.of("VALIDATION_ERROR", "Request contains malformed or invalid values."));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiErrorResponse> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        String code = status == null ? "ERROR" : status.name();
        return ResponseEntity.status(ex.getStatusCode()).body(ApiErrorResponse.of(code, ex.getReason()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                ApiErrorResponse.of("INTERNAL_ERROR", "An unexpected server error occurred."));
    }
}
