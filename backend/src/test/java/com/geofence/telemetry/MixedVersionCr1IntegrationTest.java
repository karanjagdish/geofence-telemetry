package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.AssetPositionResponse;
import com.geofence.telemetry.controller.dto.AssetTrackPointResponse;
import com.geofence.telemetry.controller.dto.AssetTrackResponse;
import com.geofence.telemetry.controller.dto.AssetsPageResponse;
import com.geofence.telemetry.controller.dto.BatchResultResponse;
import com.geofence.telemetry.controller.dto.LiveAssetsResponse;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability
@Testcontainers
class MixedVersionCr1IntegrationTest {

    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("geofence")
                    .withUsername("geofence")
                    .withPassword("geofence-test-pw");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add(
                "app.security.jwt-secret",
                () -> "test-integration-jwt-secret-at-least-32-bytes-long");
        registry.add("app.security.jwt-expires-in-sec", () -> "28800");
        registry.add("app.security.users-file", () -> "classpath:test-users.json");
        registry.add("management.server.port", () -> "0");
    }

    @LocalServerPort private int port;

    @Autowired private TestRestTemplate restTemplate;

    @Autowired private ObjectMapper objectMapper;

    @Autowired private JdbcTemplate jdbcTemplate;

    private String ingestToken;
    private String operatorToken;

    @BeforeEach
    void setUp() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        jdbcTemplate.execute(
                "TRUNCATE TABLE alert_audit, alert_outbox, alerts, asset_current, reports, rejected_reports RESTART IDENTITY");
        jdbcTemplate.update(
                "UPDATE ingest_stats_buckets SET received = 0, accepted = 0, duplicates = 0, rejected = 0");
        ingestToken = login("feed", "test-ingest-password");
        operatorToken = login("op01", "test-operator-password");
    }

    @Test
    void v2MigrationSupportsLiveV100WritesAlongsideV110IngestAndTrackFiltering() throws Exception {
        // Verify V2 expand objects (nullable column, NOT VALID check constraint, track index)
        Integer indexCount =
                jdbcTemplate.queryForObject(
                        """
                        SELECT count(*)
                        FROM pg_indexes
                        WHERE tablename = 'reports'
                          AND indexname = 'idx_reports_asset_source_type_observed_report'
                        """,
                        Integer.class);
        assertThat(indexCount).isEqualTo(1);

        Boolean checkNotValidated =
                jdbcTemplate.queryForObject(
                        """
                        SELECT NOT convalidated
                        FROM pg_constraint
                        WHERE conname = 'chk_reports_source_type'
                        """,
                        Boolean.class);
        assertThat(checkNotValidated).isTrue();

        // 1. Simulate v1.0.0 inserts/upserts omitting source_type against the V2 schema
        jdbcTemplate.update(
                """
                INSERT INTO reports (
                    report_id, asset_id, kind, observed_at, lat, lon, speed_kn, heading_deg, source, received_at
                ) VALUES
                    ('v1-sat', 'AST-MIX-01', 'AIR', '2026-11-02T06:00:00Z'::timestamptz, 35.1, 170.1, 250.0, 90.0, 'SAT-1', now()),
                    ('v1-gnd', 'AST-MIX-01', 'AIR', '2026-11-02T06:01:00Z'::timestamptz, 35.2, 170.2, 255.0, 95.0, 'GND-2', now()),
                    ('v1-unk', 'AST-MIX-01', 'AIR', '2026-11-02T06:02:00Z'::timestamptz, 35.3, 170.3, 260.0, 100.0, NULL, now())
                """);

        jdbcTemplate.update(
                """
                INSERT INTO asset_current (
                    asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, zone_ids, updated_at
                ) VALUES (
                    'AST-MIX-01', 'v1-unk', '2026-11-02T06:02:00Z'::timestamptz, 35.3, 170.3, 'AIR', 260.0, 100.0, NULL, '[]', now()
                )
                ON CONFLICT (asset_id) DO UPDATE SET
                    report_id = EXCLUDED.report_id,
                    observed_at = EXCLUDED.observed_at,
                    lat = EXCLUDED.lat,
                    lon = EXCLUDED.lon,
                    source = EXCLUDED.source,
                    updated_at = EXCLUDED.updated_at
                """);

        // v1.0.0-style SELECT omitting source_type must succeed
        String v1SelectedReportId =
                jdbcTemplate.queryForObject(
                        "SELECT report_id FROM asset_current WHERE asset_id = 'AST-MIX-01'",
                        String.class);
        assertThat(v1SelectedReportId).isEqualTo("v1-unk");

        // v1.1.0 reads seamlessly resolve sourceType even when v1.0.0 left source_type NULL
        AssetPositionResponse v1AssetDetail =
                get("/api/v1/assets/AST-MIX-01", operatorToken, AssetPositionResponse.class)
                        .getBody();
        assertThat(v1AssetDetail).isNotNull();
        assertThat(v1AssetDetail.sourceType()).isEqualTo("UNKNOWN");

        // 2. v1.1.0 ingest always derives sourceType from source; a client-sent sourceType is an
        // unknown field and is ignored (it neither overrides the derivation nor rejects the line)
        String ndjson =
                String.join(
                        "\n",
                        "{\"reportId\":\"v11-mob\",\"assetId\":\"AST-MIX-01\",\"kind\":\"AIR\",\"observedAt\":\"2026-11-02T06:03:00Z\",\"lat\":35.4,\"lon\":170.4,\"source\":\"MOB-1\"}",
                        "{\"reportId\":\"v11-explicit\",\"assetId\":\"AST-MIX-01\",\"kind\":\"AIR\",\"observedAt\":\"2026-11-02T06:04:00Z\",\"lat\":35.5,\"lon\":170.5,\"source\":\"XYZ-9\",\"sourceType\":\"SATELLITE\"}",
                        "{\"reportId\":\"v11-bad\",\"assetId\":\"AST-MIX-01\",\"kind\":\"AIR\",\"observedAt\":\"2026-11-02T06:05:00Z\",\"lat\":35.6,\"lon\":170.6,\"source\":\"SAT-1\",\"sourceType\":\"INVALID_ENUM\"}");

        BatchResultResponse batchResult = ingestBatch(ndjson);
        assertThat(batchResult.received()).isEqualTo(3);
        assertThat(batchResult.accepted()).isEqualTo(3);
        assertThat(batchResult.rejected()).isZero();

        // Verify persisted source_type values in both reports and asset_current
        String currentSourceType =
                jdbcTemplate.queryForObject(
                        "SELECT source_type FROM asset_current WHERE asset_id = 'AST-MIX-01'",
                        String.class);
        assertThat(currentSourceType).isEqualTo("SATELLITE");

        List<String> persistedReportTypes =
                jdbcTemplate.queryForList(
                        "SELECT source_type FROM reports WHERE asset_id = 'AST-MIX-01' ORDER BY observed_at ASC",
                        String.class);
        assertThat(persistedReportTypes)
                .containsExactly(null, null, null, "MOBILE", "UNKNOWN", "SATELLITE");

        // 3. Verify GET /api/v1/assets, /assets/{id}, and /live/assets expose sourceType
        AssetsPageResponse assetsPage =
                get(
                                "/api/v1/assets?bbox=169.0,34.0,172.0,36.0",
                                operatorToken,
                                AssetsPageResponse.class)
                        .getBody();
        assertThat(assetsPage).isNotNull();
        assertThat(assetsPage.items()).hasSize(1);
        assertThat(assetsPage.items().get(0).sourceType()).isEqualTo("SATELLITE");

        LiveAssetsResponse liveAssets =
                get(
                                "/api/v1/live/assets?bbox=169.0,34.0,172.0,36.0",
                                operatorToken,
                                LiveAssetsResponse.class)
                        .getBody();
        assertThat(liveAssets).isNotNull();
        assertThat(liveAssets.items()).hasSize(1);
        assertThat(liveAssets.items().get(0).sourceType()).isEqualTo("SATELLITE");

        // 4. Verify GET /api/v1/assets/{assetId}/track returns sourceType and filters accurately
        AssetTrackResponse fullTrack =
                get("/api/v1/assets/AST-MIX-01/track", operatorToken, AssetTrackResponse.class)
                        .getBody();
        assertThat(fullTrack).isNotNull();
        assertThat(fullTrack.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly(
                        "v1-sat", "v1-gnd", "v1-unk", "v11-mob", "v11-explicit", "v11-bad");
        assertThat(fullTrack.items())
                .extracting(AssetTrackPointResponse::sourceType)
                .containsExactly(
                        "SATELLITE", "GROUND", "UNKNOWN", "MOBILE", "UNKNOWN", "SATELLITE");

        AssetTrackResponse satTrack =
                get(
                                "/api/v1/assets/AST-MIX-01/track?sourceType=SATELLITE",
                                operatorToken,
                                AssetTrackResponse.class)
                        .getBody();
        assertThat(satTrack).isNotNull();
        assertThat(satTrack.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("v1-sat", "v11-bad");

        AssetTrackResponse gndTrack =
                get(
                                "/api/v1/assets/AST-MIX-01/track?sourceType=GROUND",
                                operatorToken,
                                AssetTrackResponse.class)
                        .getBody();
        assertThat(gndTrack).isNotNull();
        assertThat(gndTrack.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("v1-gnd");

        AssetTrackResponse mobTrack =
                get(
                                "/api/v1/assets/AST-MIX-01/track?sourceType=MOBILE",
                                operatorToken,
                                AssetTrackResponse.class)
                        .getBody();
        assertThat(mobTrack).isNotNull();
        assertThat(mobTrack.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("v11-mob");

        AssetTrackResponse unkTrack =
                get(
                                "/api/v1/assets/AST-MIX-01/track?sourceType=UNKNOWN",
                                operatorToken,
                                AssetTrackResponse.class)
                        .getBody();
        assertThat(unkTrack).isNotNull();
        assertThat(unkTrack.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("v1-unk", "v11-explicit");

        // 5. Invalid sourceType query param -> RFC 9457 400 VALIDATION_FAILED
        assertProblem(
                getRaw("/api/v1/assets/AST-MIX-01/track?sourceType=BOGUS", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets/AST-MIX-01/track?sourceType=", operatorToken),
                400,
                "VALIDATION_FAILED");

        // 6. A v1.0.0 instance moves the current position in place: it updates source but cannot
        // touch source_type, which still holds SATELLITE from the v1.1.0 write above. v1.1.0
        // must not trust that stale column for the current position.
        jdbcTemplate.update(
                """
                UPDATE asset_current
                SET report_id = 'v1-late-gnd', observed_at = '2026-11-02T06:06:00Z'::timestamptz,
                    source = 'GND-7', updated_at = now()
                WHERE asset_id = 'AST-MIX-01'
                """);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT source_type FROM asset_current WHERE asset_id = 'AST-MIX-01'",
                                String.class))
                .isEqualTo("SATELLITE");
        AssetPositionResponse afterV1Write =
                get("/api/v1/assets/AST-MIX-01", operatorToken, AssetPositionResponse.class)
                        .getBody();
        assertThat(afterV1Write).isNotNull();
        assertThat(afterV1Write.sourceType()).isEqualTo("GROUND");
        LiveAssetsResponse liveAfterV1Write =
                get(
                                "/api/v1/live/assets?bbox=169.0,34.0,172.0,36.0",
                                operatorToken,
                                LiveAssetsResponse.class)
                        .getBody();
        assertThat(liveAfterV1Write).isNotNull();
        assertThat(liveAfterV1Write.items().get(0).sourceType()).isEqualTo("GROUND");
    }

    private BatchResultResponse ingestBatch(String ndjsonBody) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(NDJSON);
        headers.setBearerAuth(ingestToken);
        ResponseEntity<BatchResultResponse> response =
                restTemplate.exchange(
                        url("/api/v1/reports/batch"),
                        HttpMethod.POST,
                        new HttpEntity<>(ndjsonBody, headers),
                        BatchResultResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private <T> ResponseEntity<T> get(String path, String token, Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(
                url(path), HttpMethod.GET, new HttpEntity<>(headers), responseType);
    }

    private ResponseEntity<String> getRaw(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(
                url(path), HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private void assertProblem(
            ResponseEntity<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.getStatusCode().value()).isEqualTo(expectedStatus);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().toString())
                .startsWith("application/problem+json");
        JsonNode root = objectMapper.readTree(response.getBody());
        assertThat(root.path("status").asInt()).isEqualTo(expectedStatus);
        assertThat(root.path("code").asText()).isEqualTo(expectedCode);
    }

    private String login(String username, String password) {
        ResponseEntity<LoginResponse> response =
                restTemplate.postForEntity(
                        url("/api/v1/auth/login"),
                        new LoginRequest(username, password),
                        LoginResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody().accessToken();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
