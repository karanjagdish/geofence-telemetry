package com.geofence.telemetry.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ProblemResponseWriter problemWriter;

    public GlobalExceptionHandler(ProblemResponseWriter problemWriter) {
        this.problemWriter = problemWriter;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemResponse> handleApiException(
            ApiException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(ex.code(), ex.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemResponse> handleValidation(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        String detail =
                ex.getBindingResult().getFieldErrors().stream()
                        .findFirst()
                        .map(err -> err.getField() + ": " + err.getDefaultMessage())
                        .orElse("Request validation failed");
        return problemWriter.toResponseEntity(ProblemCode.VALIDATION_FAILED, detail, request);
    }

    @ExceptionHandler({
        ConstraintViolationException.class,
        MethodArgumentTypeMismatchException.class,
        MissingServletRequestParameterException.class
    })
    public ResponseEntity<ProblemResponse> handleBadParameter(
            Exception ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.VALIDATION_FAILED, "Invalid request parameter", request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemResponse> handleUnreadableBody(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.VALIDATION_FAILED, "Malformed request payload", request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemResponse> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type", request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemResponse> handlePayloadTooLarge(
            MaxUploadSizeExceededException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.PAYLOAD_TOO_LARGE, "Payload exceeds maximum allowed size", request);
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ProblemResponse> handleNotFound(
            Exception ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.NOT_FOUND, "Requested resource was not found", request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemResponse> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ex.getStatusCode().value(),
                "Method not allowed",
                ProblemCode.VALIDATION_FAILED,
                "HTTP method is not supported for this endpoint",
                request);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemResponse> handleAuthentication(
            AuthenticationException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.UNAUTHENTICATED, "Authentication required", request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemResponse> handleAccessDenied(
            AccessDeniedException ex, HttpServletRequest request) {
        return problemWriter.toResponseEntity(
                ProblemCode.FORBIDDEN, "Insufficient permissions", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemResponse> handleUnexpected(
            Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception for path={}", request.getRequestURI(), ex);
        return problemWriter.toResponseEntity(
                ProblemCode.INTERNAL_ERROR, "An unexpected internal error occurred", request);
    }
}
