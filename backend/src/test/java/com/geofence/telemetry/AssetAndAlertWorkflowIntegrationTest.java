package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.AlertAuditEntryResponse;
import com.geofence.telemetry.controller.dto.AlertAuditResponse;
import com.geofence.telemetry.controller.dto.AlertResponse;
import com.geofence.telemetry.controller.dto.AlertsPageResponse;
import com.geofence.telemetry.controller.dto.AssetPositionResponse;
import com.geofence.telemetry.controller.dto.AssetTrackPointResponse;
import com.geofence.telemetry.controller.dto.AssetTrackResponse;
import com.geofence.telemetry.controller.dto.AssetsPageResponse;
import com.geofence.telemetry.controller.dto.BatchResultResponse;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import com.geofence.telemetry.security.AuthenticatedUser;
import com.geofence.telemetry.security.JwtTokenService;
import com.geofence.telemetry.security.Role;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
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
class AssetAndAlertWorkflowIntegrationTest {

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

    @LocalManagementPort private int managementPort;

    @Autowired private TestRestTemplate restTemplate;

    @Autowired private ObjectMapper objectMapper;

    @Autowired private JdbcTemplate jdbcTemplate;

    @Autowired private JwtTokenService jwtTokenService;

    private String ingestToken;
    private String operatorToken;
    private String secondOperatorToken;
    private String supervisorToken;

    @BeforeEach
    void setUp() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        jdbcTemplate.execute(
                "TRUNCATE TABLE alert_audit, alert_outbox, alerts, asset_current, reports, rejected_reports RESTART IDENTITY");
        jdbcTemplate.update(
                "UPDATE ingest_stats_buckets SET received = 0, accepted = 0, duplicates = 0, rejected = 0");

        ingestToken = login("feed", "test-ingest-password");
        operatorToken = login("op01", "test-operator-password");
        secondOperatorToken =
                jwtTokenService
                        .issueToken(new AuthenticatedUser("op02", Role.OPERATOR))
                        .accessToken();
        supervisorToken = login("sup01", "test-supervisor-password");
    }

    @Test
    void assetQueriesEnforceValidationRbacAntimeridianBboxAndTrackOrder() throws Exception {
        // RBAC checks
        assertProblem(getRaw("/api/v1/assets?bbox=0,0,10,10", null), 401, "UNAUTHENTICATED");
        assertProblem(getRaw("/api/v1/assets?bbox=0,0,10,10", ingestToken), 403, "FORBIDDEN");
        assertProblem(getRaw("/api/v1/assets/AST-001", ingestToken), 403, "FORBIDDEN");
        assertProblem(getRaw("/api/v1/assets/AST-001/track", ingestToken), 403, "FORBIDDEN");

        // Ingest assets:
        // AST-Z01 inside Z-01 (168.4, 38.3) with multiple out-of-order reports & nullable fields
        // AST-WEST at (178.5, 35.0) and AST-EAST at (-178.5, 35.5) across antimeridian
        // AST-OUT at (10.0, 10.0) outside antimeridian bbox
        String batch =
                String.join(
                        "\n",
                        reportJson("r-track-2", "AST-Z01", "2026-11-02T06:05:00Z", 38.3, 168.4),
                        "{\"reportId\":\"r-track-1\",\"assetId\":\"AST-Z01\",\"kind\":\"SURFACE\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":37.5,\"lon\":168.1,\"speedKn\":null,\"headingDeg\":null,\"source\":null}",
                        "{\"reportId\":\"r-track-3\",\"assetId\":\"AST-Z01\",\"kind\":\"SURFACE\",\"observedAt\":\"2026-11-02T06:05:00Z\",\"lat\":38.35,\"lon\":168.45,\"speedKn\":null,\"headingDeg\":null,\"source\":\"AIS\"}",
                        reportJson("r-west-1", "AST-WEST", "2026-11-02T06:01:00Z", 35.0, 178.5),
                        reportJson("r-east-1", "AST-EAST", "2026-11-02T06:02:00Z", 35.5, -178.5),
                        reportJson("r-out-1", "AST-OUT", "2026-11-02T06:03:00Z", 10.0, 10.0));
        ingestBatch(batch);

        // Normal bbox + limit=1 truncation check (AST-Z01 and AST-WEST are in 160,30..179,40)
        ResponseEntity<AssetsPageResponse> page1Resp =
                get(
                        "/api/v1/assets?bbox=160.0,30.0,179.0,40.0&limit=1",
                        operatorToken,
                        AssetsPageResponse.class);
        assertThat(page1Resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AssetsPageResponse page1 = page1Resp.getBody();
        assertThat(page1).isNotNull();
        assertThat(page1.truncated()).isTrue();
        assertThat(page1.items()).hasSize(1);
        assertThat(page1.items().get(0).assetId()).isEqualTo("AST-WEST");

        // Normal bbox with full limit
        AssetsPageResponse fullNormal =
                get(
                                "/api/v1/assets?bbox=160.0,30.0,179.0,40.0",
                                supervisorToken,
                                AssetsPageResponse.class)
                        .getBody();
        assertThat(fullNormal).isNotNull();
        assertThat(fullNormal.truncated()).isFalse();
        assertThat(fullNormal.items())
                .extracting(AssetPositionResponse::assetId)
                .containsExactly("AST-WEST", "AST-Z01");

        // Antimeridian bbox (minLon > maxLon): 175.0,30.0,-175.0,40.0
        AssetsPageResponse antiResp =
                get(
                                "/api/v1/assets?bbox=175.0,30.0,-175.0,40.0",
                                operatorToken,
                                AssetsPageResponse.class)
                        .getBody();
        assertThat(antiResp).isNotNull();
        assertThat(antiResp.truncated()).isFalse();
        assertThat(antiResp.items())
                .extracting(AssetPositionResponse::assetId)
                .containsExactly("AST-EAST", "AST-WEST");

        // Single asset detail with parsed zoneIds and nullable fields
        AssetPositionResponse detail =
                get("/api/v1/assets/AST-Z01", operatorToken, AssetPositionResponse.class).getBody();
        assertThat(detail).isNotNull();
        assertThat(detail.reportId()).isEqualTo("r-track-3");
        assertThat(detail.zoneIds()).containsExactly("Z-01");
        assertThat(detail.speedKn()).isNull();
        assertThat(detail.headingDeg()).isNull();

        // Unknown asset -> 404 NOT_FOUND
        assertProblem(getRaw("/api/v1/assets/AST-NOPE", operatorToken), 404, "NOT_FOUND");
        assertProblem(getRaw("/api/v1/assets/AST-NOPE/track", operatorToken), 404, "NOT_FOUND");

        // Track chronological ordering (observed_at ASC, report_id ASC) + truncation
        AssetTrackResponse trackLimited =
                get("/api/v1/assets/AST-Z01/track?limit=2", operatorToken, AssetTrackResponse.class)
                        .getBody();
        assertThat(trackLimited).isNotNull();
        assertThat(trackLimited.truncated()).isTrue();
        assertThat(trackLimited.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("r-track-1", "r-track-2");

        // Track with from/to offset timestamps (06:05:00Z == 10:05:00+04:00)
        AssetTrackResponse trackFiltered =
                get(
                                "/api/v1/assets/AST-Z01/track?from=2026-11-02T10:05:00%2B04:00&to=2026-11-02T06:05:00Z",
                                operatorToken, AssetTrackResponse.class)
                        .getBody();
        assertThat(trackFiltered).isNotNull();
        assertThat(trackFiltered.truncated()).isFalse();
        assertThat(trackFiltered.items())
                .extracting(AssetTrackPointResponse::reportId)
                .containsExactly("r-track-2", "r-track-3");

        // 400 VALIDATION_FAILED on bad bbox, limit, and track timestamps
        assertProblem(getRaw("/api/v1/assets", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(getRaw("/api/v1/assets?bbox=", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(getRaw("/api/v1/assets?bbox=1,2,3", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=1,2,NaN,4", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=-181,0,10,10", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=0,20,10,10", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=0,-91,10,10", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=0,0,10,10&limit=0", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets?bbox=0,0,10,10&limit=5001", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets/AST-Z01/track?from=2026-11-02T06:00:00", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets/AST-Z01/track?to=not-a-timestamp", operatorToken),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/assets/AST-Z01/track?limit=5001", operatorToken),
                400,
                "VALIDATION_FAILED");
    }

    @Test
    void alertKeysetPaginationVisitsEveryAlertExactlyOnceUnderConcurrentInserts() throws Exception {
        // Seed 5 initial alerts (same batch gives identical opened_at -> exercises tie-breaker
        // too!)
        ingestBatch(
                String.join(
                        "\n",
                        reportJson("r-a1", "AST-101", "2026-11-02T06:00:00Z", 38.3, 168.4),
                        reportJson("r-a2", "AST-102", "2026-11-02T06:00:00Z", 38.3, 168.4),
                        reportJson("r-a3", "AST-103", "2026-11-02T06:00:00Z", 38.3, 168.4),
                        reportJson("r-a4", "AST-104", "2026-11-02T06:00:00Z", 35.3, 171.0),
                        reportJson("r-a5", "AST-105", "2026-11-02T06:00:00Z", 35.3, 171.0)));

        // Validation errors on /api/v1/alerts
        assertProblem(
                getRaw("/api/v1/alerts?status=BOGUS", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(getRaw("/api/v1/alerts?limit=0", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(getRaw("/api/v1/alerts?limit=501", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(getRaw("/api/v1/alerts?cursor=", operatorToken), 400, "VALIDATION_FAILED");
        assertProblem(
                getRaw("/api/v1/alerts?cursor=not_valid_cursor", operatorToken),
                400,
                "VALIDATION_FAILED");

        // Page 1 (limit=2)
        AlertsPageResponse p1 =
                get("/api/v1/alerts?limit=2", operatorToken, AlertsPageResponse.class).getBody();
        assertThat(p1).isNotNull();
        assertThat(p1.items()).hasSize(2);
        assertThat(p1.nextCursor()).isNotNull();

        // Insert 2 more alerts mid-traversal
        ingestBatch(
                String.join(
                        "\n",
                        reportJson("r-a6", "AST-106", "2026-11-02T06:01:00Z", 38.3, 168.4),
                        reportJson("r-a7", "AST-107", "2026-11-02T06:01:00Z", 35.3, 171.0)));

        List<String> collectedIds = new ArrayList<>();
        p1.items().forEach(a -> collectedIds.add(a.alertId()));
        String cursor = p1.nextCursor();

        while (cursor != null) {
            AlertsPageResponse nextPage =
                    get(
                                    "/api/v1/alerts?limit=2&cursor=" + cursor,
                                    operatorToken,
                                    AlertsPageResponse.class)
                            .getBody();
            assertThat(nextPage).isNotNull();
            assertThat(nextPage.items()).isNotEmpty();
            nextPage.items().forEach(a -> collectedIds.add(a.alertId()));
            cursor = nextPage.nextCursor();
        }

        // All 7 alerts visited exactly once with zero duplicates and zero skips
        List<String> expectedDbOrder =
                jdbcTemplate.queryForList(
                        "SELECT alert_id FROM alerts ORDER BY opened_at ASC, alert_id ASC",
                        String.class);
        assertThat(collectedIds).hasSize(7);
        assertThat(new LinkedHashSet<>(collectedIds)).hasSize(7);
        assertThat(collectedIds).containsExactlyElementsOf(expectedDbOrder);

        // Filter by zoneId & assetId
        AlertsPageResponse filtered =
                get(
                                "/api/v1/alerts?status=OPEN&zoneId=Z-02&assetId=AST-104",
                                operatorToken,
                                AlertsPageResponse.class)
                        .getBody();
        assertThat(filtered).isNotNull();
        assertThat(filtered.nextCursor()).isNull();
        assertThat(filtered.items()).hasSize(1);
        assertThat(filtered.items().get(0).assetId()).isEqualTo("AST-104");
        assertThat(filtered.items().get(0).zoneId()).isEqualTo("Z-02");
    }

    @Test
    void alertWorkflowEnforcesRbacStateMatrixIdempotencyAndAuditOutbox() throws Exception {
        ingestBatch(reportJson("r-wf-1", "AST-201", "2026-11-02T06:00:00Z", 38.3, 168.4));
        String alertId =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-201'", String.class);
        assertThat(alertId).isNotBlank();

        // RBAC & 404 checks
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/claim", null, null),
                401,
                "UNAUTHENTICATED");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/claim", ingestToken, null),
                403,
                "FORBIDDEN");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/release", ingestToken, null),
                403,
                "FORBIDDEN");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/resolve", ingestToken, "{\"note\":\"ok\"}"),
                403,
                "FORBIDDEN");
        assertProblem(getRaw("/api/v1/alerts/no-such-alert", operatorToken), 404, "NOT_FOUND");
        assertProblem(
                getRaw("/api/v1/alerts/no-such-alert/audit", operatorToken), 404, "NOT_FOUND");
        assertProblem(
                postRaw("/api/v1/alerts/no-such-alert/claim", operatorToken, null),
                404,
                "NOT_FOUND");
        assertProblem(
                postRaw("/api/v1/alerts/no-such-alert/release", operatorToken, null),
                404,
                "NOT_FOUND");
        assertProblem(
                postRaw("/api/v1/alerts/no-such-alert/resolve", operatorToken, "{\"note\":\"ok\"}"),
                404,
                "NOT_FOUND");

        // Cannot release or resolve OPEN alert -> 409 INVALID_STATE
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/release", operatorToken, null),
                409,
                "INVALID_STATE");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"premature\"}"),
                409,
                "INVALID_STATE");

        // op01 claims OPEN -> CLAIMED
        ResponseEntity<AlertResponse> claim1 =
                post(
                        "/api/v1/alerts/" + alertId + "/claim",
                        operatorToken,
                        null,
                        AlertResponse.class);
        assertThat(claim1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(claim1.getBody()).isNotNull();
        assertThat(claim1.getBody().status()).isEqualTo("CLAIMED");
        assertThat(claim1.getBody().claimedBy()).isEqualTo("op01");
        assertThat(claim1.getBody().claimedAt()).isNotNull();

        // Idempotent self-claim by op01 -> 200 OK, 0 new audit or outbox rows
        int auditCountAfterClaim = countAuditRows(alertId);
        int outboxCountAfterClaim = countOutboxRows(alertId);
        assertThat(auditCountAfterClaim).isEqualTo(2); // OPENED, CLAIMED
        assertThat(outboxCountAfterClaim).isEqualTo(2);

        ResponseEntity<AlertResponse> selfClaim =
                post(
                        "/api/v1/alerts/" + alertId + "/claim",
                        operatorToken,
                        null,
                        AlertResponse.class);
        assertThat(selfClaim.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(selfClaim.getBody()).isEqualTo(claim1.getBody());
        assertThat(countAuditRows(alertId)).isEqualTo(auditCountAfterClaim);
        assertThat(countOutboxRows(alertId)).isEqualTo(outboxCountAfterClaim);

        // Claim by another OPERATOR or SUPERVISOR while claimed -> 409 ALERT_ALREADY_CLAIMED
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/claim", secondOperatorToken, null),
                409,
                "ALERT_ALREADY_CLAIMED");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/claim", supervisorToken, null),
                409,
                "ALERT_ALREADY_CLAIMED");

        // Non-owner OPERATOR cannot release or resolve -> 403 NOT_ALERT_OWNER
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/release", secondOperatorToken, null),
                403,
                "NOT_ALERT_OWNER");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        secondOperatorToken,
                        "{\"note\":\"steal\"}"),
                403,
                "NOT_ALERT_OWNER");

        // SUPERVISOR can release an alert claimed by op01 -> OPEN
        ResponseEntity<AlertResponse> supRelease =
                post(
                        "/api/v1/alerts/" + alertId + "/release",
                        supervisorToken,
                        null,
                        AlertResponse.class);
        assertThat(supRelease.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(supRelease.getBody()).isNotNull();
        assertThat(supRelease.getBody().status()).isEqualTo("OPEN");
        assertThat(supRelease.getBody().claimedBy()).isNull();
        assertThat(supRelease.getBody().claimedAt()).isNull();

        // op02 claims, then releases own alert
        post(
                "/api/v1/alerts/" + alertId + "/claim",
                secondOperatorToken,
                null,
                AlertResponse.class);
        ResponseEntity<AlertResponse> ownerRelease =
                post(
                        "/api/v1/alerts/" + alertId + "/release",
                        secondOperatorToken,
                        null,
                        AlertResponse.class);
        assertThat(ownerRelease.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownerRelease.getBody().status()).isEqualTo("OPEN");

        // op01 claims again for resolve validation & resolution tests
        post("/api/v1/alerts/" + alertId + "/claim", operatorToken, null, AlertResponse.class);

        // Resolve note validation -> 400 VALIDATION_FAILED
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/resolve", operatorToken, null),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/resolve", operatorToken, "{}"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/resolve", operatorToken, "{\"note\":null}"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"   \"}"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/resolve", operatorToken, "{\"note\":123}"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"" + "x".repeat(501) + "\"}"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"  " + "x".repeat(500) + "\"}"),
                400,
                "VALIDATION_FAILED");

        // Valid resolve by op01 (trimmed note stored)
        ResponseEntity<AlertResponse> resolved =
                post(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"  Confirmed scheduled transit  \"}",
                        AlertResponse.class);
        assertThat(resolved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resolved.getBody()).isNotNull();
        assertThat(resolved.getBody().status()).isEqualTo("RESOLVED");
        assertThat(resolved.getBody().resolvedBy()).isEqualTo("op01");
        assertThat(resolved.getBody().resolvedAt()).isNotNull();
        assertThat(resolved.getBody().resolutionNote()).isEqualTo("Confirmed scheduled transit");

        // Idempotent self-resolve by op01 -> 200 OK, 0 new audit or outbox rows
        int auditCountAfterResolve = countAuditRows(alertId);
        int outboxCountAfterResolve = countOutboxRows(alertId);
        ResponseEntity<AlertResponse> selfResolve =
                post(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        operatorToken,
                        "{\"note\":\"Different note ignored on idempotent repeat\"}",
                        AlertResponse.class);
        assertThat(selfResolve.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(selfResolve.getBody()).isEqualTo(resolved.getBody());
        assertThat(countAuditRows(alertId)).isEqualTo(auditCountAfterResolve);
        assertThat(countOutboxRows(alertId)).isEqualTo(outboxCountAfterResolve);

        // Resolved by another user (op02 or sup01) -> 409 INVALID_STATE
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        secondOperatorToken,
                        "{\"note\":\"again\"}"),
                409,
                "INVALID_STATE");
        assertProblem(
                postRaw(
                        "/api/v1/alerts/" + alertId + "/resolve",
                        supervisorToken,
                        "{\"note\":\"sup override\"}"),
                409,
                "INVALID_STATE");

        // Claim or release on RESOLVED -> 409 INVALID_STATE
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/claim", operatorToken, null),
                409,
                "INVALID_STATE");
        assertProblem(
                postRaw("/api/v1/alerts/" + alertId + "/release", supervisorToken, null),
                409,
                "INVALID_STATE");

        // Audit trail chronological order
        AlertAuditResponse audit =
                get("/api/v1/alerts/" + alertId + "/audit", operatorToken, AlertAuditResponse.class)
                        .getBody();
        assertThat(audit).isNotNull();
        assertThat(audit.items())
                .extracting(
                        AlertAuditEntryResponse::action,
                        AlertAuditEntryResponse::actor,
                        AlertAuditEntryResponse::fromStatus,
                        AlertAuditEntryResponse::toStatus)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("OPENED", "system", null, "OPEN"),
                        org.assertj.core.groups.Tuple.tuple("CLAIMED", "op01", "OPEN", "CLAIMED"),
                        org.assertj.core.groups.Tuple.tuple("RELEASED", "sup01", "CLAIMED", "OPEN"),
                        org.assertj.core.groups.Tuple.tuple("CLAIMED", "op02", "OPEN", "CLAIMED"),
                        org.assertj.core.groups.Tuple.tuple("RELEASED", "op02", "CLAIMED", "OPEN"),
                        org.assertj.core.groups.Tuple.tuple("CLAIMED", "op01", "OPEN", "CLAIMED"),
                        org.assertj.core.groups.Tuple.tuple(
                                "RESOLVED", "op01", "CLAIMED", "RESOLVED"));

        // Verify supervisor can resolve an alert claimed by op01
        ingestBatch(reportJson("r-wf-2", "AST-202", "2026-11-02T06:00:00Z", 35.3, 171.0));
        String alertId2 =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-202'", String.class);
        post("/api/v1/alerts/" + alertId2 + "/claim", operatorToken, null, AlertResponse.class);
        ResponseEntity<AlertResponse> supResolve =
                post(
                        "/api/v1/alerts/" + alertId2 + "/resolve",
                        supervisorToken,
                        "{\"note\":\"Supervisor resolved\"}",
                        AlertResponse.class);
        assertThat(supResolve.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(supResolve.getBody().resolvedBy()).isEqualTo("sup01");

        // Verify Micrometer alerts.transitions metrics
        String prometheus =
                restTemplate.getForObject(
                        "http://localhost:" + managementPort + "/actuator/prometheus",
                        String.class);
        assertThat(prometheus)
                .contains("alerts_transitions_total")
                .contains("action=\"claimed\"")
                .contains("action=\"released\"")
                .contains("action=\"resolved\"")
                .contains("action=\"conflict\"");
    }

    @Test
    void r4r5ParallelClaimRaceProducesExactlyOneWinnerAndSingleAuditOutboxRow() throws Exception {
        ingestBatch(reportJson("r-race-1", "AST-RACE", "2026-11-02T06:00:00Z", 38.3, 168.4));
        String alertId =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-RACE'", String.class);
        assertThat(alertId).isNotBlank();

        int threads = 10;
        List<String> tokens = new ArrayList<>(threads);
        for (int i = 0; i < threads; i++) {
            tokens.add(
                    jwtTokenService
                            .issueToken(new AuthenticatedUser("op-race-" + i, Role.OPERATOR))
                            .accessToken());
        }

        List<ResponseEntity<String>> responses =
                runConcurrently(
                        threads,
                        idx ->
                                postRaw(
                                        "/api/v1/alerts/" + alertId + "/claim",
                                        tokens.get(idx),
                                        null));

        List<ResponseEntity<String>> winners = new ArrayList<>();
        List<ResponseEntity<String>> conflicts = new ArrayList<>();
        for (ResponseEntity<String> resp : responses) {
            if (resp.getStatusCode() == HttpStatus.OK) {
                winners.add(resp);
            } else {
                conflicts.add(resp);
            }
        }

        assertThat(winners).hasSize(1);
        assertThat(conflicts).hasSize(9);

        String winningActor =
                objectMapper.readTree(winners.get(0).getBody()).path("claimedBy").asText();
        assertThat(winningActor).startsWith("op-race-");

        for (ResponseEntity<String> conflict : conflicts) {
            assertProblem(conflict, 409, "ALERT_ALREADY_CLAIMED");
        }

        String dbClaimedBy =
                jdbcTemplate.queryForObject(
                        "SELECT claimed_by FROM alerts WHERE alert_id = ?", String.class, alertId);
        assertThat(dbClaimedBy).isEqualTo(winningActor);

        Integer claimedAuditCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM alert_audit WHERE alert_id = ? AND action = 'CLAIMED'",
                        Integer.class,
                        alertId);
        Integer claimedOutboxCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM alert_outbox WHERE alert_id = ? AND event_type = 'CLAIMED'",
                        Integer.class,
                        alertId);
        assertThat(claimedAuditCount).isEqualTo(1);
        assertThat(claimedOutboxCount).isEqualTo(1);
    }

    @Test
    void apiTimestampsAreIsoUtcWithExactlyThreeFractionalDigits() throws Exception {
        ingestBatch(reportJson("r-ts-1", "AST-TS", "2026-11-02T06:00:00Z", 38.3, 168.4));

        JsonNode asset =
                objectMapper.readTree(getRaw("/api/v1/assets/AST-TS", operatorToken).getBody());
        assertThat(asset.path("observedAt").asText()).isEqualTo("2026-11-02T06:00:00.000Z");

        String alertId =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-TS'", String.class);
        JsonNode claimed =
                objectMapper.readTree(
                        postRaw("/api/v1/alerts/" + alertId + "/claim", operatorToken, null)
                                .getBody());
        String millisUtc = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z";
        assertThat(claimed.path("openedAt").asText()).matches(millisUtc);
        assertThat(claimed.path("claimedAt").asText()).matches(millisUtc);
        assertThat(claimed.path("triggerObservedAt").asText())
                .isEqualTo("2026-11-02T06:00:00.000Z");
    }

    private int countAuditRows(String alertId) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM alert_audit WHERE alert_id = ?",
                        Integer.class,
                        alertId);
        return count != null ? count : 0;
    }

    private int countOutboxRows(String alertId) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM alert_outbox WHERE alert_id = ?",
                        Integer.class,
                        alertId);
        return count != null ? count : 0;
    }

    private void ingestBatch(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(ingestToken);
        headers.setContentType(NDJSON);
        ResponseEntity<BatchResultResponse> response =
                restTemplate.exchange(
                        url("/api/v1/reports/batch"),
                        HttpMethod.POST,
                        new HttpEntity<>(body, headers),
                        BatchResultResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().rejected()).isZero();
    }

    private <T> List<T> runConcurrently(int threads, ConcurrentTask<T> task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>(threads);
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int index = i;
                futures.add(
                        executor.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    return task.run(index);
                                }));
            }
            ready.await();
            start.countDown();
            List<T> results = new ArrayList<>(threads);
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    @FunctionalInterface
    private interface ConcurrentTask<T> {
        T run(int threadIndex) throws Exception;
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

    private <T> ResponseEntity<T> get(String path, String bearerToken, Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        if (bearerToken != null) {
            headers.setBearerAuth(bearerToken);
        }
        return restTemplate.exchange(
                URI.create(url(path)), HttpMethod.GET, new HttpEntity<>(headers), responseType);
    }

    private ResponseEntity<String> getRaw(String path, String bearerToken) {
        return get(path, bearerToken, String.class);
    }

    private <T> ResponseEntity<T> post(
            String path, String bearerToken, String jsonBody, Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        if (bearerToken != null) {
            headers.setBearerAuth(bearerToken);
        }
        if (jsonBody != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return restTemplate.exchange(
                URI.create(url(path)),
                HttpMethod.POST,
                new HttpEntity<>(jsonBody, headers),
                responseType);
    }

    private ResponseEntity<String> postRaw(String path, String bearerToken, String jsonBody) {
        return post(path, bearerToken, jsonBody, String.class);
    }

    private void assertProblem(
            ResponseEntity<String> response, int expectedStatus, String expectedCode)
            throws Exception {
        assertThat(response.getStatusCode().value()).isEqualTo(expectedStatus);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().toString())
                .startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode json = objectMapper.readTree(response.getBody());
        assertThat(json.path("code").asText()).isEqualTo(expectedCode);
    }

    private static String reportJson(
            String reportId, String assetId, String observedAt, double lat, double lon) {
        return String.format(
                "{\"reportId\":\"%s\",\"assetId\":\"%s\",\"kind\":\"SURFACE\",\"observedAt\":\"%s\",\"lat\":%s,\"lon\":%s,\"speedKn\":12.5,\"headingDeg\":180.0,\"source\":\"SAT-1\"}",
                reportId, assetId, observedAt, lat, lon);
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
