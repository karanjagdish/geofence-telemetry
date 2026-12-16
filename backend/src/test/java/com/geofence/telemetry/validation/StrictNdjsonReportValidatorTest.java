package com.geofence.telemetry.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StrictNdjsonReportValidatorTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-11-02T06:00:00Z"), ZoneOffset.UTC);

    private final ReportValidator validator =
            new StrictNdjsonReportValidator(new ObjectMapper(), FIXED_CLOCK);

    @Test
    void acceptsValidReportWithOffsetAndUnknownFieldsAndNormalizesToUtc() {
        String line =
                """
                {"reportId":"rep-001","assetId":"AST-00417","kind":"SURFACE","observedAt":"2026-11-02T10:00:05.120+04:00","lat":35.41267,"lon":170.88421,"speedKn":14.2,"headingDeg":271.4,"source":"SAT-2","altM":120,"meta":{"rx":1}}
                """
                        .trim();

        ValidationOutcome outcome = validator.validateLine(1, line);
        assertThat(outcome).isInstanceOf(ValidationOutcome.Valid.class);
        ValidatedReport report = ((ValidationOutcome.Valid) outcome).report();
        assertThat(report.reportId()).isEqualTo("rep-001");
        assertThat(report.assetId()).isEqualTo("AST-00417");
        assertThat(report.kind()).isEqualTo("SURFACE");
        assertThat(report.observedAt()).isEqualTo(Instant.parse("2026-11-02T06:00:05.120Z"));
        assertThat(report.lat()).isEqualTo(35.41267);
        assertThat(report.lon()).isEqualTo(170.88421);
        assertThat(report.speedKn()).isEqualTo(14.2);
        assertThat(report.headingDeg()).isEqualTo(271.4);
        assertThat(report.source()).isEqualTo("SAT-2");
        assertThat(report.sourceType()).isEqualTo(SourceType.SATELLITE);
        assertThat(report.anomalous()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{not-json",
                "{\"reportId\":\"r1\"",
                "<html><body>502 Bad Gateway</body></html>",
                "\"heartbeat\"",
                "[1, 2, 3]",
                "12345",
                "true",
                "null",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10} trailing"
            })
    void rejectsMalformedJsonAndNonObjectRoots(String line) {
        ValidationOutcome outcome = validator.validateLine(3, line);
        assertRejected(outcome, 3, RejectionCode.MALFORMED_JSON);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":null,\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"r1\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"\",\"lat\":10,\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":null,\"lon\":10}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":\"\"}"
            })
    void rejectsMissingNullOrEmptyRequiredFields(String line) {
        ValidationOutcome outcome = validator.validateLine(1, line);
        assertRejected(outcome, 1, RejectionCode.MISSING_FIELD);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":\"34.5\",\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":\"170.0\"}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":true,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":[34.5],\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":90.001,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":-90.001,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":180.001}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":-180.001}"
            })
    void rejectsNonNumericOrOutOfRangeCoordinates(String line) {
        ValidationOutcome outcome = validator.validateLine(2, line);
        assertRejected(outcome, 2, RejectionCode.INVALID_COORDINATE);
    }

    @Test
    void acceptsBoundaryCoordinates() {
        String line =
                """
                {"reportId":"r-bounds","assetId":"AST-001","observedAt":"2026-11-02T06:00:00Z","lat":-90.0,"lon":180.0}
                """
                        .trim();
        ValidationOutcome outcome = validator.validateLine(1, line);
        assertThat(outcome).isInstanceOf(ValidationOutcome.Valid.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":1730527205120,\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:05.120\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"not-a-timestamp\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":true,\"lat\":34.5,\"lon\":170.0}"
            })
    void rejectsNumericNaiveOrInvalidTimestamps(String line) {
        ValidationOutcome outcome = validator.validateLine(4, line);
        assertRejected(outcome, 4, RejectionCode.INVALID_TIMESTAMP);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"reportId\":\"r1\",\"assetId\":\" AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001 \",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"ast-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AB\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"' OR 1=1 --\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"<script>alert(1)</script>\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":12345,\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"   \",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":12345,\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0,\"speedKn\":\"fast\"}",
                "{\"reportId\":\"r1\\u0000\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0,\"kind\":\"AIR\\u0000\"}",
                "{\"reportId\":\"r1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0,\"source\":\"SAT\\u0000\"}"
            })
    void rejectsInvalidAssetIdReportIdAndOptionalFieldTypes(String line) {
        ValidationOutcome outcome = validator.validateLine(5, line);
        assertRejected(outcome, 5, RejectionCode.INVALID_FIELD);
    }

    @Test
    void rejectsReportIdLongerThan64Characters() {
        String tooLongReportId = "r".repeat(65);
        String line =
                "{\"reportId\":\""
                        + tooLongReportId
                        + "\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":34.5,\"lon\":170.0}";
        assertRejected(validator.validateLine(1, line), 1, RejectionCode.INVALID_FIELD);
    }

    @Test
    void enforcesStrictValidationOrderAcrossMultipleErrors() {
        // Missing field beats invalid coordinate, invalid timestamp, and invalid assetId
        String missingAndBad =
                """
                {"reportId":"","assetId":"bad","observedAt":"naive","lat":"NaN","lon":10}
                """
                        .trim();
        assertRejected(validator.validateLine(1, missingAndBad), 1, RejectionCode.MISSING_FIELD);

        // Invalid coordinate beats invalid timestamp and invalid assetId
        String badCoordAndTs =
                """
                {"reportId":"r1","assetId":"bad","observedAt":"naive","lat":"34.5","lon":10}
                """
                        .trim();
        assertRejected(
                validator.validateLine(1, badCoordAndTs), 1, RejectionCode.INVALID_COORDINATE);

        // Invalid timestamp beats invalid assetId
        String badTsAndAsset =
                """
                {"reportId":"r1","assetId":"bad","observedAt":1730527205120,"lat":34.5,"lon":10}
                """
                        .trim();
        assertRejected(
                validator.validateLine(1, badTsAndAsset), 1, RejectionCode.INVALID_TIMESTAMP);
    }

    @Test
    void acceptsContractValidAnomaliesAndFlagsThemAsAnomalous() {
        String nullIsland =
                """
                {"reportId":"a1","assetId":"AST-001","observedAt":"2026-11-02T06:00:00Z","lat":0.0,"lon":0.0}
                """
                        .trim();
        String negativeSpeed =
                """
                {"reportId":"a2","assetId":"AST-001","observedAt":"2026-11-02T06:00:00Z","lat":35.0,"lon":170.0,"speedKn":-3.5}
                """
                        .trim();
        String wrappedHeading =
                """
                {"reportId":"a3","assetId":"AST-001","observedAt":"2026-11-02T06:00:00Z","lat":35.0,"lon":170.0,"headingDeg":405.0}
                """
                        .trim();
        String epoch1970 =
                """
                {"reportId":"a4","assetId":"AST-001","observedAt":"1970-01-01T00:00:00Z","lat":35.0,"lon":170.0}
                """
                        .trim();
        String future2031 =
                """
                {"reportId":"a5","assetId":"AST-001","observedAt":"2031-06-15T12:00:00Z","lat":35.0,"lon":170.0}
                """
                        .trim();

        for (String line :
                new String[] {nullIsland, negativeSpeed, wrappedHeading, epoch1970, future2031}) {
            ValidationOutcome outcome = validator.validateLine(1, line);
            assertThat(outcome).isInstanceOf(ValidationOutcome.Valid.class);
            assertThat(((ValidationOutcome.Valid) outcome).report().anomalous()).isTrue();
        }
    }

    @Test
    void derivesSourceTypeFromSourcePrefixAndValidatesExplicitSourceType() {
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s1\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"source\":\"SAT-3\"}"))
                .isEqualTo(SourceType.SATELLITE);
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s2\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"source\":\"GND-1\"}"))
                .isEqualTo(SourceType.GROUND);
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s3\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"source\":\"MOB-2\"}"))
                .isEqualTo(SourceType.MOBILE);
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s4\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"source\":\"XYZ-9\"}"))
                .isEqualTo(SourceType.UNKNOWN);
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s5\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0}"))
                .isEqualTo(SourceType.UNKNOWN);
        assertThat(
                        validSourceType(
                                "{\"reportId\":\"s6\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"source\":\"XYZ-9\",\"sourceType\":\"MOBILE\"}"))
                .isEqualTo(SourceType.MOBILE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"reportId\":\"s7\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"sourceType\":\"satellite\"}",
                "{\"reportId\":\"s8\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"sourceType\":\"AIR\"}",
                "{\"reportId\":\"s9\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"sourceType\":\"\"}",
                "{\"reportId\":\"s10\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0,\"sourceType\":123}"
            })
    void rejectsInvalidExplicitSourceType(String line) {
        ValidationOutcome outcome = validator.validateLine(1, line);
        assertRejected(outcome, 1, RejectionCode.INVALID_FIELD);
    }

    private SourceType validSourceType(String line) {
        ValidationOutcome outcome = validator.validateLine(1, line);
        assertThat(outcome).isInstanceOf(ValidationOutcome.Valid.class);
        return ((ValidationOutcome.Valid) outcome).report().sourceType();
    }

    private static void assertRejected(
            ValidationOutcome outcome, int expectedLine, RejectionCode expectedCode) {
        assertThat(outcome).isInstanceOf(ValidationOutcome.Rejected.class);
        ValidationOutcome.Rejected rejected = (ValidationOutcome.Rejected) outcome;
        assertThat(rejected.lineNumber()).isEqualTo(expectedLine);
        assertThat(rejected.code()).isEqualTo(expectedCode);
        assertThat(rejected.detail()).isNotBlank();
    }
}
