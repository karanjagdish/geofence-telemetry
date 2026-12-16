package com.geofence.telemetry.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.repository.LiveAssetRepository;
import com.geofence.telemetry.repository.LiveAssetRepository.LiveAssetRow;
import com.geofence.telemetry.validation.SourceType;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class LiveAssetService {

    public static final int DEFAULT_LIMIT = 3000;
    public static final int MAX_LIMIT = 5000;

    // updated_at is stamped when an ingest batch starts but becomes visible at commit, so a row
    // can commit with updated_at below a cursor already handed out. Re-reading a short window
    // catches it; clients key positions by asset, so repeats are harmless.
    // shortcut: assumes ingest transactions commit within 2 s; a commit-ordered sequence would
    // remove the assumption.
    static final Duration DELTA_OVERLAP = Duration.ofSeconds(2);

    private final LiveAssetRepository liveAssetRepository;
    private final ObjectMapper objectMapper;

    public LiveAssetService(LiveAssetRepository liveAssetRepository, ObjectMapper objectMapper) {
        this.liveAssetRepository = liveAssetRepository;
        this.objectMapper = objectMapper;
    }

    public LiveAssetsPage queryViewport(String bboxRaw, String sinceRaw, int limit) {
        BoundingBox bbox = parseBbox(bboxRaw);
        Instant since = parseSince(sinceRaw);
        validateLimit(limit);

        Instant serverTime = Instant.now();
        List<LiveAssetRow> rows =
                liveAssetRepository.findInBbox(
                        bbox.minLon(),
                        bbox.minLat(),
                        bbox.maxLon(),
                        bbox.maxLat(),
                        since == null ? null : since.minus(DELTA_OVERLAP),
                        limit + 1);
        boolean truncated = rows.size() > limit;
        List<LiveAssetRow> boundedRows = truncated ? rows.subList(0, limit) : rows;

        List<LiveAssetItem> items = new ArrayList<>(boundedRows.size());
        Instant maxUpdatedAt = null;
        for (LiveAssetRow row : boundedRows) {
            if (maxUpdatedAt == null || row.updatedAt().isAfter(maxUpdatedAt)) {
                maxUpdatedAt = row.updatedAt();
            }
            items.add(
                    new LiveAssetItem(
                            row.assetId(),
                            row.kind(),
                            row.reportId(),
                            row.observedAt(),
                            row.lat(),
                            row.lon(),
                            row.speedKn(),
                            row.headingDeg(),
                            row.source(),
                            SourceType.fromSource(row.source())
                                    .name(), // see AssetService.toPositionView
                            parseZoneIds(row.zoneIdsJson()),
                            row.updatedAt()));
        }

        Instant cursor = maxUpdatedAt != null ? maxUpdatedAt : (since != null ? since : serverTime);
        if (since != null && cursor.isBefore(since)) {
            cursor = since; // overlap rows alone must not move the cursor backwards
        }
        boolean snapshot = since == null;
        return new LiveAssetsPage(serverTime, cursor, snapshot, List.copyOf(items), truncated);
    }

    private static BoundingBox parseBbox(String bboxRaw) {
        if (bboxRaw == null || bboxRaw.isBlank()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox must be minLon,minLat,maxLon,maxLat");
        }
        String[] parts = bboxRaw.split(",", -1);
        if (parts.length != 4) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox must contain 4 comma-separated numbers");
        }
        double minLon = parseFiniteCoord(parts[0], "minLon");
        double minLat = parseFiniteCoord(parts[1], "minLat");
        double maxLon = parseFiniteCoord(parts[2], "maxLon");
        double maxLat = parseFiniteCoord(parts[3], "maxLat");

        if (minLat < -90.0 || maxLat > 90.0 || minLat > maxLat) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "bbox latitudes must satisfy -90 <= minLat <= maxLat <= 90");
        }
        if (minLon < -180.0 || minLon > 180.0 || maxLon < -180.0 || maxLon > 180.0) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox longitudes must be within [-180, 180]");
        }
        return new BoundingBox(minLon, minLat, maxLon, maxLat);
    }

    private static double parseFiniteCoord(String raw, String name) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(ProblemCode.VALIDATION_FAILED, name + " must not be empty");
        }
        try {
            double value = Double.parseDouble(trimmed);
            if (!Double.isFinite(value)) {
                throw new ApiException(ProblemCode.VALIDATION_FAILED, name + " must be finite");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, name + " must be a valid number", ex);
        }
    }

    private static Instant parseSince(String sinceRaw) {
        if (sinceRaw == null) {
            return null;
        }
        String trimmed = sinceRaw.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "since must be a valid ISO-8601 timestamp");
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ex) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "since must be a valid ISO-8601 timestamp", ex);
        }
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "limit must be between 1 and " + MAX_LIMIT);
        }
    }

    private List<String> parseZoneIds(String zoneIdsJson) {
        if (zoneIdsJson == null || zoneIdsJson.isBlank() || "[]".equals(zoneIdsJson)) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(zoneIdsJson);
            if (!node.isArray() || node.isEmpty()) {
                return List.of();
            }
            List<String> zoneIds = new ArrayList<>(node.size());
            for (JsonNode item : node) {
                if (item.isTextual()) {
                    zoneIds.add(item.asText());
                }
            }
            return List.copyOf(zoneIds);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to parse stored asset_current.zone_ids", ex);
        }
    }

    private record BoundingBox(double minLon, double minLat, double maxLon, double maxLat) {}

    public record LiveAssetItem(
            String assetId,
            String kind,
            String reportId,
            Instant observedAt,
            double lat,
            double lon,
            Double speedKn,
            Double headingDeg,
            String source,
            String sourceType,
            List<String> zoneIds,
            Instant updatedAt) {}

    public record LiveAssetsPage(
            Instant serverTime,
            Instant cursor,
            boolean snapshot,
            List<LiveAssetItem> items,
            boolean truncated) {}
}
