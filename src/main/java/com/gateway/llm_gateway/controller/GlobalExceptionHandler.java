package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Uniform OpenAPI error envelope handler preventing stack-trace leakage and
 * normalizing validation, JSON constraint (depth/size), type-mismatch, and
 * unexpected server errors across all controllers.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex,
                                                                HttpServletRequest request) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        return buildError(HttpStatus.BAD_REQUEST, "invalid_request", message, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody(HttpMessageNotReadableException ex,
                                                                    HttpServletRequest request) {
        String rootMsg = ex.getMostSpecificCause() != null ? ex.getMostSpecificCause().getMessage() : ex.getMessage();
        String message = (rootMsg != null && rootMsg.toLowerCase().contains("nesting depth"))
                ? "JSON document exceeds maximum allowed nesting depth"
                : "Malformed or unreadable JSON request body";
        return buildError(HttpStatus.BAD_REQUEST, "invalid_request", message, request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                                                  HttpServletRequest request) {
        return buildError(HttpStatus.BAD_REQUEST, "invalid_request",
                "Invalid value for parameter '" + ex.getName() + "'", request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex,
                                                                     HttpServletRequest request) {
        return buildError(HttpStatus.BAD_REQUEST, "invalid_request", ex.getMessage(), request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(NoResourceFoundException ex,
                                                              HttpServletRequest request) {
        return buildError(HttpStatus.NOT_FOUND, "not_found",
                "Resource not found: " + ex.getResourcePath(), request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception ex,
                                                                HttpServletRequest request) {
        String reqId = resolveRequestId(request);
        log.error("Unhandled exception for request {}: {}", reqId, ex.getMessage(), ex);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                "An unexpected internal error occurred", request);
    }

    private ResponseEntity<Map<String, Object>> buildError(HttpStatus status,
                                                           String type,
                                                           String message,
                                                           HttpServletRequest request) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", type);
        error.put("message", message != null ? message : status.getReasonPhrase());
        String reqId = resolveRequestId(request);
        if (reqId != null) {
            error.put("request_id", reqId);
        }
        return ResponseEntity.status(status).body(Map.of("error", error));
    }

    private String resolveRequestId(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object attr = request.getAttribute(RateLimitFilter.REQUEST_ID_ATTR);
        return attr instanceof String s && !s.isBlank() ? s : null;
    }
}

