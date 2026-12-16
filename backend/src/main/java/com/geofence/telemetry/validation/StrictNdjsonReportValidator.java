package com.geofence.telemetry.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Stateless NDJSON line validator enforcing the strict contract order:
 *
 * <ol>
 *   <li>{@link RejectionCode#MALFORMED_JSON}
 *   <li>{@link RejectionCode#MISSING_FIELD}
 *   <li>{@link RejectionCode#INVALID_COORDINATE}
 *   <li>{@link RejectionCode#INVALID_TIMESTAMP}
 *   <li>{@link RejectionCode#INVALID_FIELD}
 * </ol>
 */
public final class StrictNdjsonReportValidator implements ReportValidator {

    private static final List<String> REQUIRED_FIELDS =
            List.of("reportId", "assetId", "observedAt", "lat", "lon");
    private static final Pattern ASSET_ID_PATTERN = Pattern.compile("^[A-Z0-9][A-Z0-9-]{2,31}$");
    private static final int MAX_REPORT_ID_LENGTH = 64;
    private static final int MAX_KIND_LENGTH = 32;
    private static final int MAX_SOURCE_LENGTH = 128;
    private static final Instant MIN_EXPECTED_INSTANT = Instant.parse("2000-01-01T00:00:00Z");

    private final ObjectMapper strictMapper;
    private final Clock clock;

    public StrictNdjsonReportValidator(ObjectMapper objectMapper) {
        this(objectMapper, Clock.systemUTC());
    }

    public StrictNdjsonReportValidator(ObjectMapper objectMapper, Clock clock) {
        this.strictMapper =
                Objects.requireNonNull(objectMapper, "objectMapper must not be null")
                        .copy()
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public ValidationOutcome validateLine(int lineNumber, String rawLine) {
        if (rawLine == null) {
            return rejected(lineNumber, RejectionCode.MALFORMED_JSON, "Line is null", "");
        }

        final JsonNode root;
        try {
            root = strictMapper.readTree(rawLine);
        } catch (JsonProcessingException ex) {
            return rejected(
                    lineNumber, RejectionCode.MALFORMED_JSON, "Line is not valid JSON", rawLine);
        }

        if (root == null || !root.isObject()) {
            return rejected(
                    lineNumber,
                    RejectionCode.MALFORMED_JSON,
                    "Line must be a JSON object",
                    rawLine);
        }

        for (String requiredField : REQUIRED_FIELDS) {
            JsonNode fieldNode = root.get(requiredField);
            if (fieldNode == null
                    || fieldNode.isNull()
                    || (fieldNode.isTextual() && fieldNode.asText().isEmpty())) {
                return rejected(
                        lineNumber,
                        RejectionCode.MISSING_FIELD,
                        "Required field '" + requiredField + "' is missing or empty",
                        rawLine);
            }
        }

        Double lat = parseCoordinate(root.get("lat"), -90.0, 90.0);
        if (lat == null) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_COORDINATE,
                    "Field 'lat' must be a finite number in [-90, 90]",
                    rawLine);
        }

        Double lon = parseCoordinate(root.get("lon"), -180.0, 180.0);
        if (lon == null) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_COORDINATE,
                    "Field 'lon' must be a finite number in [-180, 180]",
                    rawLine);
        }

        Instant observedAt = parseObservedAt(root.get("observedAt"));
        if (observedAt == null) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_TIMESTAMP,
                    "Field 'observedAt' must be an ISO-8601 timestamp with offset or Z",
                    rawLine);
        }

        JsonNode reportIdNode = root.get("reportId");
        if (!reportIdNode.isTextual()) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'reportId' must be a string",
                    rawLine);
        }
        String reportId = reportIdNode.asText();
        if (reportId.isBlank()
                || reportId.length() > MAX_REPORT_ID_LENGTH
                || containsNul(reportId)) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'reportId' must be non-blank, at most 64 characters and free of NUL",
                    rawLine);
        }

        JsonNode assetIdNode = root.get("assetId");
        if (!assetIdNode.isTextual()) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'assetId' must be a string",
                    rawLine);
        }
        String assetId = assetIdNode.asText();
        if (!ASSET_ID_PATTERN.matcher(assetId).matches()) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'assetId' must match ^[A-Z0-9][A-Z0-9-]{2,31}$",
                    rawLine);
        }

        String kind = parseOptionalText(root.get("kind"), MAX_KIND_LENGTH);
        if (hasInvalidOptionalText(root.get("kind"), kind)) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'kind' must be a string of at most 32 characters without NUL",
                    rawLine);
        }

        Double speedKn = parseOptionalFiniteNumber(root.get("speedKn"));
        if (hasInvalidOptionalNumber(root.get("speedKn"), speedKn)) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'speedKn' must be a finite number",
                    rawLine);
        }

        Double headingDeg = parseOptionalFiniteNumber(root.get("headingDeg"));
        if (hasInvalidOptionalNumber(root.get("headingDeg"), headingDeg)) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'headingDeg' must be a finite number",
                    rawLine);
        }

        String source = parseOptionalText(root.get("source"), MAX_SOURCE_LENGTH);
        if (hasInvalidOptionalText(root.get("source"), source)) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'source' must be a string of at most 128 characters without NUL",
                    rawLine);
        }

        SourceType sourceType = parseOrDeriveSourceType(root.get("sourceType"), source);
        if (sourceType == null) {
            return rejected(
                    lineNumber,
                    RejectionCode.INVALID_FIELD,
                    "Field 'sourceType' must be one of SATELLITE, GROUND, MOBILE, UNKNOWN",
                    rawLine);
        }

        boolean anomalous = isAnomalous(lat, lon, observedAt, speedKn, headingDeg);
        return new ValidationOutcome.Valid(
                lineNumber,
                new ValidatedReport(
                        reportId,
                        assetId,
                        kind,
                        observedAt,
                        lat,
                        lon,
                        speedKn,
                        headingDeg,
                        source,
                        sourceType,
                        anomalous));
    }

    private boolean isAnomalous(
            double lat, double lon, Instant observedAt, Double speedKn, Double headingDeg) {
        if (lat == 0.0 && lon == 0.0) {
            return true;
        }
        if (speedKn != null && speedKn < 0.0) {
            return true;
        }
        if (headingDeg != null && (headingDeg < 0.0 || headingDeg >= 360.0)) {
            return true;
        }
        Instant maxExpectedInstant = clock.instant().plus(365, ChronoUnit.DAYS);
        return observedAt.isBefore(MIN_EXPECTED_INSTANT) || observedAt.isAfter(maxExpectedInstant);
    }

    private static Double parseCoordinate(JsonNode node, double min, double max) {
        if (node == null || !node.isNumber()) {
            return null;
        }
        double value = node.doubleValue();
        if (!Double.isFinite(value) || value < min || value > max) {
            return null;
        }
        return value;
    }

    private static Instant parseObservedAt(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(node.asText()).toInstant();
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static String parseOptionalText(JsonNode node, int maxLength) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String value = node.asText();
        return value.length() <= maxLength && !containsNul(value) ? value : null;
    }

    // PostgreSQL text cannot store U+0000; letting it through fails the whole batch insert (R6).
    private static boolean containsNul(String value) {
        return value.indexOf('\u0000') >= 0;
    }

    private static boolean hasInvalidOptionalText(JsonNode node, String parsed) {
        return node != null && !node.isNull() && parsed == null;
    }

    private static Double parseOptionalFiniteNumber(JsonNode node) {
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.doubleValue();
        return Double.isFinite(value) ? value : null;
    }

    private static boolean hasInvalidOptionalNumber(JsonNode node, Double parsed) {
        return node != null && !node.isNull() && parsed == null;
    }

    private static SourceType parseOrDeriveSourceType(JsonNode node, String source) {
        if (node == null || node.isNull()) {
            return SourceType.fromSource(source);
        }
        if (!node.isTextual()) {
            return null;
        }
        return SourceType.parseExact(node.asText());
    }

    private static ValidationOutcome.Rejected rejected(
            int lineNumber, RejectionCode code, String detail, String rawLine) {
        return new ValidationOutcome.Rejected(lineNumber, code, detail, rawLine);
    }
}
