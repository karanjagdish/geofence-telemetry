package com.geofence.telemetry.controller;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.controller.dto.BatchResultResponse;
import com.geofence.telemetry.controller.dto.BatchResultResponse.BatchRejectionItem;
import com.geofence.telemetry.controller.dto.StatsResponse;
import com.geofence.telemetry.service.IngestService;
import com.geofence.telemetry.service.IngestService.BatchIngestResult;
import com.geofence.telemetry.service.StatsService;
import com.geofence.telemetry.service.StatsService.StatsView;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class IngestController {

    private static final String NDJSON_MEDIA_TYPE = "application/x-ndjson";
    private static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    private static final int MAX_NON_EMPTY_LINES = 1000;
    private static final int READ_BUFFER_SIZE = 8192;

    private final IngestService ingestService;
    private final StatsService statsService;

    public IngestController(IngestService ingestService, StatsService statsService) {
        this.ingestService = ingestService;
        this.statsService = statsService;
    }

    @PostMapping("/reports/batch")
    public ResponseEntity<BatchResultResponse> ingestBatch(HttpServletRequest request)
            throws IOException {
        String contentType = request.getHeader(HttpHeaders.CONTENT_TYPE);
        if (contentType == null
                || !contentType.toLowerCase(Locale.ROOT).startsWith(NDJSON_MEDIA_TYPE)) {
            throw new ApiException(
                    ProblemCode.UNSUPPORTED_MEDIA_TYPE,
                    "Content-Type must start with application/x-ndjson");
        }

        long declaredLength = request.getContentLengthLong();
        if (declaredLength > MAX_BODY_BYTES) {
            throw new ApiException(
                    ProblemCode.PAYLOAD_TOO_LARGE, "Request body exceeds maximum size of 5 MB");
        }

        String body = readBoundedUtf8Body(request.getInputStream());
        List<String> nonEmptyLines = body.lines().filter(line -> !line.isBlank()).toList();
        if (nonEmptyLines.size() > MAX_NON_EMPTY_LINES) {
            throw new ApiException(
                    ProblemCode.PAYLOAD_TOO_LARGE, "Batch exceeds maximum of 1000 non-empty lines");
        }

        BatchIngestResult result = ingestService.ingestBatch(nonEmptyLines);
        List<BatchRejectionItem> rejectionItems =
                result.rejections().stream()
                        .map(r -> new BatchRejectionItem(r.line(), r.code(), r.detail()))
                        .toList();
        return ResponseEntity.ok(
                new BatchResultResponse(
                        result.received(),
                        result.accepted(),
                        result.duplicates(),
                        result.rejected(),
                        rejectionItems));
    }

    @GetMapping("/stats")
    public ResponseEntity<StatsResponse> getStats() {
        StatsView stats = statsService.getStats();
        return ResponseEntity.ok(
                new StatsResponse(
                        stats.received(),
                        stats.accepted(),
                        stats.duplicates(),
                        stats.rejected(),
                        stats.assets(),
                        new StatsResponse.AlertCounts(
                                stats.openAlerts(),
                                stats.claimedAlerts(),
                                stats.resolvedAlerts())));
    }

    private static String readBoundedUtf8Body(InputStream inputStream) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[READ_BUFFER_SIZE];
        int totalRead = 0;
        int bytesRead;
        while ((bytesRead = inputStream.read(chunk)) != -1) {
            totalRead += bytesRead;
            if (totalRead > MAX_BODY_BYTES) {
                throw new ApiException(
                        ProblemCode.PAYLOAD_TOO_LARGE, "Request body exceeds maximum size of 5 MB");
            }
            buffer.write(chunk, 0, bytesRead);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }
}
