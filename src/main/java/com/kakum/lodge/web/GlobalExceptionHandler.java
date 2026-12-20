package com.kakum.lodge.web;

import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Maps application and request errors to the existing {@link ApiError} body. Its shape
 * ({@code timestamp, status, error, message, fields}) is part of the API contract and is unchanged.
 * Errors not handled here (for example 405 and 415) keep Spring Boot's default handling.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    public record ApiError(Instant timestamp, int status, String error, String message, Map<String, String> fields) {}

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiError> notFound(NotFoundException ex) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), Map.of());
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiError> badRequest(BadRequestException ex) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), ex.getFields());
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> conflict(ConflictException ex) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), Map.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> invalid(MethodArgumentNotValidException ex) {
        Map<String, String> fields = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(f -> fields.put(f.getField(), f.getDefaultMessage()));
        return build(HttpStatus.BAD_REQUEST, "Invalid request", fields);
    }

    /** Body is not valid JSON, or a value has the wrong type or format (e.g. a bad date, or null for a number). */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException ex) {
        String field = jsonFieldPath(ex);
        Map<String, String> fields = field.isEmpty() ? Map.of() : Map.of(field, "invalid or missing value");
        return build(HttpStatus.BAD_REQUEST, "Malformed request body", fields);
    }

    /** A path variable or query parameter cannot be converted, e.g. {@code /api/bookings/abc}. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> typeMismatch(MethodArgumentTypeMismatchException ex) {
        if (ex.getRequiredType() == LocalDate.class) {
            return build(HttpStatus.BAD_REQUEST, "Invalid request",
                    Map.of(ex.getName(), "must be a date in YYYY-MM-DD format"));
        }
        String expected = ex.getRequiredType() == null ? "value" : ex.getRequiredType().getSimpleName();
        return build(HttpStatus.BAD_REQUEST, "Invalid request",
                Map.of(ex.getName(), "must be a valid " + expected));
    }

    /** A required query parameter is absent, e.g. {@code /api/cabins/available} without {@code checkIn}. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiError> missingParameter(MissingServletRequestParameterException ex) {
        return build(HttpStatus.BAD_REQUEST, "Invalid request", Map.of(ex.getParameterName(), "is required"));
    }

    /** The JSON property path Jackson was reading when it failed (e.g. {@code checkIn}), or empty if unknown. */
    private static String jsonFieldPath(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof JacksonException jackson) {
                return jackson.getPath().stream()
                        .map(JacksonException.Reference::getPropertyName)
                        .filter(Objects::nonNull)
                        .collect(Collectors.joining("."));
            }
        }
        return "";
    }

    private ResponseEntity<ApiError> build(HttpStatus status, String message, Map<String, String> fields) {
        return ResponseEntity.status(status)
                .body(new ApiError(Instant.now(), status.value(), status.getReasonPhrase(), message, fields));
    }
}
