package com.datapulse.ai.api.exception;

import com.datapulse.ai.shared.dto.ApiErrorResponse;
import com.datapulse.ai.shared.exception.ConflictException;
import com.datapulse.ai.shared.exception.ForbiddenException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import com.datapulse.ai.shared.exception.ServiceUnavailableException;
import com.datapulse.ai.shared.exception.UnauthorizedException;
import com.datapulse.ai.shared.util.HeaderValidationUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // 1. Upload size exceeded -> 413 Payload Too Large
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException ex, WebRequest request) {
        log.warn("Payload too large: {}", ex.getMessage());
        return buildError(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "Payload Too Large",
                "Uploaded file exceeds the maximum allowed limit of 500 MB",
                request
        );
    }

    // 2. Malformed JSON or missing request body -> 400 Bad Request
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleMessageNotReadable(HttpMessageNotReadableException ex, WebRequest request) {
        log.warn("Malformed HTTP request body: {}", ex.getMessage());
        String clientMessage = "Malformed JSON request body or missing required payload";
        if (ex.getMessage() != null && ex.getMessage().contains("Required request body is missing")) {
            clientMessage = "Required request body is missing";
        }
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", clientMessage, request);
    }

    // 3. Path parameter or query param type mismatch (e.g. invalid UUID) -> 400 Bad Request
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex, WebRequest request) {
        String name = ex.getName();
        Object value = ex.getValue();
        Class<?> requiredType = ex.getRequiredType();
        String message;

        if (requiredType != null && requiredType.equals(UUID.class)) {
            message = String.format("Invalid UUID format: '%s'", value);
        } else {
            String typeName = requiredType != null ? requiredType.getSimpleName() : "valid format";
            message = String.format("Invalid value '%s' for parameter '%s'. Expected %s.", value, name, typeName);
        }
        log.warn("Type mismatch error: {}", message);
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", message, request);
    }

    // 4. Bean Validation errors (@Valid @RequestBody) -> 400 Bad Request
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidationErrors(MethodArgumentNotValidException ex, WebRequest request) {
        String validationErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> String.format("'%s': %s", err.getField(), err.getDefaultMessage()))
                .collect(Collectors.joining("; "));
        log.warn("Validation failed: {}", validationErrors);
        return buildError(HttpStatus.BAD_REQUEST, "Validation Failed", validationErrors, request);
    }

    // 5. Missing required request query parameters -> 400 Bad Request
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingParameter(MissingServletRequestParameterException ex, WebRequest request) {
        String message = String.format("Required query parameter '%s' of type '%s' is missing", ex.getParameterName(), ex.getParameterType());
        log.warn("Missing request parameter: {}", message);
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", message, request);
    }

    // 6. Missing multipart file part -> 400 Bad Request
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingPart(MissingServletRequestPartException ex, WebRequest request) {
        String message = String.format("Required multipart part '%s' is missing", ex.getRequestPartName());
        log.warn("Missing multipart part: {}", message);
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", message, request);
    }

    // 6b. Missing or malformed multipart request -> 400 Bad Request
    @ExceptionHandler(org.springframework.web.multipart.MultipartException.class)
    public ResponseEntity<ApiErrorResponse> handleMultipartException(org.springframework.web.multipart.MultipartException ex, WebRequest request) {
        log.warn("Multipart request error: {}", ex.getMessage());
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", "Current request is not a valid multipart request or missing 'file' part", request);
    }

    // 7. Unsupported HTTP method (e.g. PUT /datasets) -> 405 Method Not Allowed
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex, WebRequest request) {
        String message = String.format("HTTP method '%s' is not supported for this endpoint", ex.getMethod());
        return buildError(HttpStatus.METHOD_NOT_ALLOWED, "Method Not Allowed", message, request);
    }

    // 8. Unsupported Content-Type -> 415 Unsupported Media Type
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex, WebRequest request) {
        String message = String.format("Content-Type '%s' is not supported", ex.getContentType());
        return buildError(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Media Type", message, request);
    }

    // 9. Dedicated ResourceNotFoundException -> 404 Not Found
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleResourceNotFound(ResourceNotFoundException ex, WebRequest request) {
        log.warn("Resource not found: {}", ex.getMessage());
        return buildError(HttpStatus.NOT_FOUND, "Not Found", ex.getMessage(), request);
    }

    // 10. Business rule conflict (e.g. delete while processing) -> 409 Conflict
    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(ConflictException ex, WebRequest request) {
        log.warn("Conflict: {}", ex.getMessage());
        return buildError(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), request);
    }

    // 10b. Business logic illegal arguments -> 400 Bad Request
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgument(IllegalArgumentException ex, WebRequest request) {
        String msg = ex.getMessage() != null ? ex.getMessage() : "Invalid argument";
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", msg, request);
    }

    // 10c. Authenticated but not allowed -> 403 Forbidden
    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiErrorResponse> handleForbidden(ForbiddenException ex, WebRequest request) {
        log.warn("Forbidden: {}", ex.getMessage());
        return buildError(HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage(), request);
    }

    // 10d. Missing/invalid credentials -> 401 Unauthorized
    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ApiErrorResponse> handleUnauthorized(UnauthorizedException ex, WebRequest request) {
        log.warn("Unauthorized: {}", ex.getMessage());
        return buildError(HttpStatus.UNAUTHORIZED, "Unauthorized", ex.getMessage(), request);
    }

    // 10e. Optional integration not configured/unavailable -> 503 Service Unavailable
    @ExceptionHandler(ServiceUnavailableException.class)
    public ResponseEntity<ApiErrorResponse> handleServiceUnavailable(ServiceUnavailableException ex, WebRequest request) {
        log.warn("Service unavailable: {}", ex.getMessage());
        return buildError(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", ex.getMessage(), request);
    }

    // 11. Generic RuntimeException fallback (never leak internals) -> 500
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiErrorResponse> handleRuntime(RuntimeException ex, WebRequest request) {
        log.error("Unhandled runtime exception during request handling", ex);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", "An unexpected server error occurred", request);
    }

    // 12. General Exception fallback -> 500
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleGeneralException(Exception ex, WebRequest request) {
        log.error("Unhandled checked exception during request handling", ex);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", "An unexpected server error occurred", request);
    }

    private ResponseEntity<ApiErrorResponse> buildError(HttpStatus status, String errorTitle, String detailMessage, WebRequest request) {
        String cleanPath = request.getDescription(false).replace("uri=", "");

        // Validate incoming tracking IDs or generate safe UUIDs
        String rawTraceId = request.getHeader("X-Trace-ID");
        String rawCorrelationId = request.getHeader("X-Correlation-ID");

        String traceId = HeaderValidationUtils.validateOrGenerateId(rawTraceId);
        String correlationId = HeaderValidationUtils.validateOrGenerateId(rawCorrelationId);

        ApiErrorResponse response = new ApiErrorResponse(
                Instant.now(),
                status.value(),
                errorTitle,
                detailMessage,
                cleanPath,
                traceId
        );

        return ResponseEntity.status(status)
                .header("X-Trace-ID", traceId)
                .header("X-Correlation-ID", correlationId)
                .body(response);
    }
}
