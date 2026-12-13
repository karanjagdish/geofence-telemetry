package com.geofence.telemetry.common;

import org.springframework.http.HttpStatus;

public enum ProblemCode {
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Validation failed"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Authentication required"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "Access denied"),
    NOT_ALERT_OWNER(HttpStatus.FORBIDDEN, "Not alert owner"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "Resource not found"),
    ALERT_ALREADY_CLAIMED(HttpStatus.CONFLICT, "Alert already claimed"),
    INVALID_STATE(HttpStatus.CONFLICT, "Invalid alert state"),
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");

    private final HttpStatus status;
    private final String title;

    ProblemCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }
}
