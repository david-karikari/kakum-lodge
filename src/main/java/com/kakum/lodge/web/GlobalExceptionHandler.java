package com.kakum.lodge.web;

import com.kakum.lodge.exception.BadRequestException;
import com.kakum.lodge.exception.ConflictException;
import com.kakum.lodge.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Maps every error the API returns to the existing {@link ApiError} body. Its shape
 * ({@code timestamp, status, error, message, fields}) is part of the API contract and is unchanged.
 * Unexpected exceptions become a generic 500 whose details are logged, never returned to the client.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);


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

    /**
     * PostgreSQL chose this request as the loser of a deadlock, or a lock could not be granted. Nothing was
     * written (the transaction rolled back), so the client can simply retry.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ApiError> lockFailure(PessimisticLockingFailureException ex) {
        log.warn("Request lost a database lock race and was rolled back: {}", ex.getMostSpecificCause().getMessage());
        return build(HttpStatus.CONFLICT, "The request clashed with another change; please retry", Map.of());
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

    /** 405, keeping the standard {@code Allow} header so clients can see which methods the URL supports. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> methodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        return build(HttpStatus.METHOD_NOT_ALLOWED, "Method " + ex.getMethod() + " is not supported for this URL",
                Map.of(), ex.getHeaders());
    }

    /** 415, keeping the standard {@code Accept} header that lists the supported content types. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> unsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        MediaType sent = ex.getContentType();
        String message = sent == null
                ? "Content type is missing; send application/json"
                : "Content type '" + sent.getType() + "/" + sent.getSubtype() + "' is not supported; send application/json";
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE, message, Map.of(), ex.getHeaders());
    }

    /** A URL that matches no endpoint. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> noEndpoint(NoResourceFoundException ex) {
        return build(HttpStatus.NOT_FOUND, "No endpoint " + ex.getHttpMethod() + " /" + ex.getResourcePath(), Map.of());
    }

    /**
     * Anything else. Framework errors that carry their own status (e.g. 406) keep it; every other exception is
     * a bug, so it is logged with its stack trace and the client gets a generic 500 without internal details.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception ex) {
        if (ex instanceof ErrorResponse framework) {
            String detail = framework.getBody().getDetail();
            return build(framework.getStatusCode(), detail == null ? "Request could not be processed" : detail,
                    Map.of(), framework.getHeaders());
        }
        log.error("Unexpected error while handling a request", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error; please try again later", Map.of());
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
        return build(status, message, fields, HttpHeaders.EMPTY);
    }

    private ResponseEntity<ApiError> build(HttpStatusCode status, String message, Map<String, String> fields,
                                           HttpHeaders headers) {
        HttpStatus known = HttpStatus.resolve(status.value());
        String reason = known == null ? "Error" : known.getReasonPhrase();
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiError(Instant.now(), status.value(), reason, message, fields));
    }
}
