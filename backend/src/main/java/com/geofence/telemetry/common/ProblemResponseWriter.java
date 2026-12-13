package com.geofence.telemetry.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
public class ProblemResponseWriter {

    public static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

    private final ObjectMapper objectMapper;

    public ProblemResponseWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ResponseEntity<ProblemResponse> toResponseEntity(
            ProblemCode code, String detail, HttpServletRequest request) {
        ProblemResponse body = ProblemResponse.of(code, detail, request.getRequestURI());
        return ResponseEntity.status(code.status())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .body(body);
    }

    public ResponseEntity<ProblemResponse> toResponseEntity(
            int status, String title, ProblemCode code, String detail, HttpServletRequest request) {
        ProblemResponse body =
                ProblemResponse.of(status, title, code.name(), detail, request.getRequestURI());
        return ResponseEntity.status(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .body(body);
    }

    public void write(
            HttpServletResponse response,
            HttpServletRequest request,
            ProblemCode code,
            String detail)
            throws IOException {
        ProblemResponse body = ProblemResponse.of(code, detail, request.getRequestURI());
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), body);
    }
}
