package com.geofence.telemetry.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.repository.AssetRepository;
import com.geofence.telemetry.repository.AssetRepository.AssetCurrentRow;
import com.geofence.telemetry.repository.AssetRepository.AssetTrackRow;
import com.geofence.telemetry.validation.SourceType;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetService {

    public static final int MAX_LIST_LIMIT = 5000;
    private static final double MIN_LAT = -90.0;
    private static final double MAX_LAT = 90.0;
    private static final double MIN_LON = -180.0;
    private static final double MAX_LON = 180.0;

    private final AssetRepository assetRepository;
    private final ObjectMapper objectMapper;

    public AssetService(AssetRepository assetRepository, ObjectMapper objectMapper) {
        this.assetRepository = assetRepository;
        this.objectMapper = objectMapper;
    }

    public AssetsPageView listAssets(String bboxParam, int limit) {
        Bbox bbox = parseBbox(bboxParam);
        validateLimit(limit);

        List<AssetCurrentRow> rows =
                assetRepository.findAssetsInBbox(
                        bbox.minLon(), bbox.minLat(), bbox.maxLon(), bbox.maxLat(), limit + 1);
        boolean truncated = rows.size() > limit;
        List<AssetCurrentRow> pageRows = truncated ? rows.subList(0, limit) : rows;
        List<AssetPositionView> items = pageRows.stream().map(this::toPositionView).toList();
        return new AssetsPageView(items, truncated);
    }

    public AssetPositionView getAsset(String assetId) {
        AssetCurrentRow row =
                assetRepository
                        .findByAssetId(assetId)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                ProblemCode.NOT_FOUND,
                                                "Asset not found: " + assetId));
        return toPositionView(row);
    }

    @Transactional(readOnly = true)
    public AssetTrackPageView getAssetTrack(
            String assetId, String fromParam, String toParam, String sourceTypeParam, int limit) {
        Instant from = parseOptionalInstant(fromParam, "from");
        Instant to = parseOptionalInstant(toParam, "to");
        SourceType sourceTypeFilter = parseOptionalSourceType(sourceTypeParam);
        validateLimit(limit);

        if (!assetRepository.existsByAssetId(assetId)) {
            throw new ApiException(ProblemCode.NOT_FOUND, "Asset not found: " + assetId);
        }

        List<AssetTrackRow> rows =
                assetRepository.findTrack(
                        assetId,
                        from,
                        to,
                        sourceTypeFilter != null ? sourceTypeFilter.name() : null,
                        limit + 1);
        boolean truncated = rows.size() > limit;
        List<AssetTrackRow> pageRows = truncated ? rows.subList(0, limit) : rows;
        List<AssetTrackPointView> items =
                pageRows.stream()
                        .map(
                                r ->
                                        new AssetTrackPointView(
                                                r.reportId(),
                                                r.observedAt(),
                                                r.lat(),
                                                r.lon(),
                                                r.source(),
                                                SourceType.resolve(r.sourceType(), r.source())
                                                        .name()))
                        .toList();
        return new AssetTrackPageView(items, truncated);
    }

    private AssetPositionView toPositionView(AssetCurrentRow row) {
        return new AssetPositionView(
                row.assetId(),
                row.kind(),
                row.reportId(),
                row.observedAt(),
                row.lat(),
                row.lon(),
                row.speedKn(),
                row.headingDeg(),
                row.source(),
                // asset_current is updated in place and v1.0.0 updates source without source_type,
                // so the stored column can be stale; derive from source instead.
                SourceType.fromSource(row.source()).name(),
                parseZoneIds(row.zoneIdsJson()),
                row.updatedAt());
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
            throw new ApiException(
                    ProblemCode.INTERNAL_ERROR, "Failed to parse stored asset zoneIds", ex);
        }
    }

    private static Bbox parseBbox(String bboxParam) {
        if (bboxParam == null || bboxParam.isBlank()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox query parameter is required");
        }
        String[] parts = bboxParam.split(",", -1);
        if (parts.length != 4) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "bbox must contain 4 comma-separated numbers: minLon,minLat,maxLon,maxLat");
        }
        double minLon = parseFiniteDouble(parts[0], "minLon");
        double minLat = parseFiniteDouble(parts[1], "minLat");
        double maxLon = parseFiniteDouble(parts[2], "maxLon");
        double maxLat = parseFiniteDouble(parts[3], "maxLat");

        if (minLat < MIN_LAT || minLat > MAX_LAT || maxLat < MIN_LAT || maxLat > MAX_LAT) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox latitudes must be within [-90, 90]");
        }
        if (minLon < MIN_LON || minLon > MAX_LON || maxLon < MIN_LON || maxLon > MAX_LON) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox longitudes must be within [-180, 180]");
        }
        if (minLat > maxLat) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "bbox minLat must be less than or equal to maxLat");
        }
        return new Bbox(minLon, minLat, maxLon, maxLat);
    }

    private static double parseFiniteDouble(String token, String fieldName) {
        if (token == null || token.isBlank()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox " + fieldName + " must not be blank");
        }
        try {
            double value = Double.parseDouble(token.trim());
            if (!Double.isFinite(value)) {
                throw new ApiException(
                        ProblemCode.VALIDATION_FAILED,
                        "bbox " + fieldName + " must be a finite number");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "bbox " + fieldName + " must be a valid number");
        }
    }

    private static Instant parseOptionalInstant(String value, String paramName) {
        if (value == null) {
            return null;
        }
        if (value.isBlank()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    paramName + " must be an ISO-8601 timestamp with offset");
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ex) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    paramName + " must be a valid ISO-8601 timestamp with offset");
        }
    }

    private static SourceType parseOptionalSourceType(String value) {
        if (value == null) {
            return null;
        }
        SourceType parsed = SourceType.parseExact(value);
        if (parsed == null) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "sourceType must be one of SATELLITE, GROUND, MOBILE, UNKNOWN");
        }
        return parsed;
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "limit must be between 1 and " + MAX_LIST_LIMIT);
        }
    }

    private record Bbox(double minLon, double minLat, double maxLon, double maxLat) {}

    public record AssetPositionView(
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

    public record AssetsPageView(List<AssetPositionView> items, boolean truncated) {}

    public record AssetTrackPointView(
            String reportId,
            Instant observedAt,
            double lat,
            double lon,
            String source,
            String sourceType) {}

    public record AssetTrackPageView(List<AssetTrackPointView> items, boolean truncated) {}
}
