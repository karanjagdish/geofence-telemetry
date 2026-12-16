package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.BatchResultResponse;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import com.geofence.telemetry.controller.dto.StatsResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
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
class IngestIntegrationTest {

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

    @BeforeEach
    void setUp() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        jdbcTemplate.execute(
                "TRUNCATE TABLE alert_audit, alert_outbox, alerts, asset_current, reports, rejected_reports RESTART IDENTITY");
        jdbcTemplate.update(
                "UPDATE ingest_stats_buckets SET received = 0, accepted = 0, duplicates = 0, rejected = 0");
    }

    @Test
    void guardrailsEnforceAuthRbacContentTypeAndPayloadLimits() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        String operatorToken = login("op01", "test-operator-password");
        String supervisorToken = login("sup01", "test-supervisor-password");

        String sampleLine = reportJson("r-guard-1", "AST-001", "2026-11-02T06:00:00Z", 10.0, 10.0);

        // 401 when unauthenticated
        assertProblem(postBatchRaw(null, NDJSON, sampleLine), 401, "UNAUTHENTICATED");
        assertProblem(
                restTemplate.getForEntity(url("/api/v1/stats"), String.class),
                401,
                "UNAUTHENTICATED");

        // 403 when OPERATOR or SUPERVISOR calls /reports/batch
        assertProblem(postBatchRaw(operatorToken, NDJSON, sampleLine), 403, "FORBIDDEN");
        assertProblem(postBatchRaw(supervisorToken, NDJSON, sampleLine), 403, "FORBIDDEN");

        // 415 when Content-Type is not application/x-ndjson
        assertProblem(
                postBatchRaw(ingestToken, MediaType.APPLICATION_JSON, sampleLine),
                415,
                "UNSUPPORTED_MEDIA_TYPE");
        assertProblem(
                postBatchRaw(ingestToken, MediaType.TEXT_PLAIN, sampleLine),
                415,
                "UNSUPPORTED_MEDIA_TYPE");

        // 413 when > 1,000 non-empty lines
        StringBuilder tooManyLines = new StringBuilder();
        for (int i = 0; i < 1001; i++) {
            tooManyLines
                    .append(
                            reportJson(
                                    "r-limit-" + i, "AST-001", "2026-11-02T06:00:00Z", 10.0, 10.0))
                    .append('\n');
        }
        assertProblem(
                postBatchRaw(ingestToken, NDJSON, tooManyLines.toString()),
                413,
                "PAYLOAD_TOO_LARGE");

        // 413 when > 5 MB
        String oversizedLine =
                "{\"reportId\":\"r-big\",\"assetId\":\"AST-001\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":10,\"lon\":10,\"pad\":\""
                        + "x".repeat(5 * 1024 * 1024 + 64)
                        + "\"}";
        assertProblem(postBatchRaw(ingestToken, NDJSON, oversizedLine), 413, "PAYLOAD_TOO_LARGE");

        // 200 OK at exact 1,000 non-empty lines limit
        StringBuilder exactMaxLines = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            exactMaxLines
                    .append(
                            reportJson(
                                    "r-exact-" + i, "AST-001", "2026-11-02T06:00:00Z", 10.0, 10.0))
                    .append('\n');
        }
        ResponseEntity<BatchResultResponse> maxOk =
                postBatch(ingestToken, NDJSON, exactMaxLines.toString());
        assertThat(maxOk.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(maxOk.getBody()).isNotNull();
        assertThat(maxOk.getBody().received()).isEqualTo(1000);
        assertThat(maxOk.getBody().accepted()).isEqualTo(1000);

        // 200 OK with Content-Type charset parameter and empty batch
        ResponseEntity<BatchResultResponse> emptyResp =
                postBatch(
                        ingestToken,
                        MediaType.parseMediaType("application/x-ndjson; charset=utf-8"),
                        "\n   \n");
        assertThat(emptyResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptyResp.getBody()).isNotNull();
        assertThat(emptyResp.getBody().received()).isZero();

        // 200 OK for /stats across all authenticated roles
        assertThat(getStats(ingestToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getStats(operatorToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getStats(supervisorToken).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void r1ConcurrentDuplicateReportIdsInsertOnceAndFirstPayloadWins() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        int threads = 8;
        int reportsPerBatch = 50;

        List<String> payloads = new ArrayList<>(threads);
        for (int t = 0; t < threads; t++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < reportsPerBatch; i++) {
                double lat = 10.0 + t;
                double lon = 20.0 + t;
                sb.append(
                                reportJson(
                                        "r1-dup-" + i,
                                        "AST-100",
                                        "2026-11-02T06:00:" + String.format("%02d", i) + ".000Z",
                                        lat,
                                        lon))
                        .append('\n');
            }
            payloads.add(sb.toString());
        }

        List<BatchResultResponse> results =
                runConcurrently(
                        threads,
                        t -> {
                            ResponseEntity<BatchResultResponse> resp =
                                    postBatch(ingestToken, NDJSON, payloads.get(t));
                            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
                            return resp.getBody();
                        });

        int totalReceived = results.stream().mapToInt(BatchResultResponse::received).sum();
        int totalAccepted = results.stream().mapToInt(BatchResultResponse::accepted).sum();
        int totalDuplicates = results.stream().mapToInt(BatchResultResponse::duplicates).sum();

        assertThat(totalReceived).isEqualTo(threads * reportsPerBatch);
        assertThat(totalAccepted).isEqualTo(reportsPerBatch);
        assertThat(totalDuplicates).isEqualTo((threads - 1) * reportsPerBatch);

        Integer storedReports =
                jdbcTemplate.queryForObject("SELECT count(*) FROM reports", Integer.class);
        assertThat(storedReports).isEqualTo(reportsPerBatch);

        // Re-deliver an existing reportId with conflicting coordinates inside restricted zone Z-01.
        String conflictingDuplicate =
                reportJson("r1-dup-49", "AST-100", "2026-11-02T06:00:49.000Z", 38.3, 168.4);
        BatchResultResponse dupResp =
                postBatch(ingestToken, NDJSON, conflictingDuplicate).getBody();
        assertThat(dupResp).isNotNull();
        assertThat(dupResp.accepted()).isZero();
        assertThat(dupResp.duplicates()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM alerts", Integer.class))
                .isZero();
    }

    @Test
    void r2ConcurrentOutOfOrderReportsNeverRegressAssetCurrentOrTriggerLateAlerts()
            throws Exception {
        String ingestToken = login("feed", "test-ingest-password");

        // First establish newest report at t=10 outside all zones (10.0, 10.0).
        String newestOutside =
                reportJson("r2-t10", "AST-200", "2026-11-02T06:00:10.000Z", 10.0, 10.0);
        BatchResultResponse initial = postBatch(ingestToken, NDJSON, newestOutside).getBody();
        assertThat(initial).isNotNull();
        assertThat(initial.accepted()).isEqualTo(1);

        // Concurrently send 8 late batches inside restricted zone Z-01 (38.3, 168.4) at t=1..8.
        int threads = 8;
        runConcurrently(
                threads,
                t -> {
                    String lateInsideZ01 =
                            reportJson(
                                    "r2-late-" + t,
                                    "AST-200",
                                    "2026-11-02T06:00:0" + (t + 1) + ".000Z",
                                    38.3,
                                    168.4);
                    ResponseEntity<BatchResultResponse> resp =
                            postBatch(ingestToken, NDJSON, lateInsideZ01);
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
                    return resp.getBody();
                });

        // All 9 reports are stored in reports, asset_current remains at r2-t10 (10.0, 10.0), and 0
        // alerts opened.
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM reports", Integer.class))
                .isEqualTo(9);
        Map<String, Object> current =
                jdbcTemplate.queryForMap(
                        "SELECT report_id, lat, lon, zone_ids FROM asset_current WHERE asset_id = 'AST-200'");
        assertThat(current.get("report_id")).isEqualTo("r2-t10");
        assertThat(current.get("lat")).isEqualTo(10.0);
        assertThat(current.get("lon")).isEqualTo(10.0);
        assertThat(current.get("zone_ids")).isEqualTo("[]");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM alerts", Integer.class))
                .isZero();

        // Tie-breaking at identical observedAt uses report_id ASC/DESC: r2-t10-b > r2-t10.
        String tieWinner =
                reportJson("r2-t10-b", "AST-200", "2026-11-02T06:00:10.000Z", 11.0, 11.0);
        postBatch(ingestToken, NDJSON, tieWinner);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT report_id FROM asset_current WHERE asset_id = 'AST-200'",
                                String.class))
                .isEqualTo("r2-t10-b");
    }

    @Test
    void r3AndR5ZoneTransitionsOverlapsAdvisoryConcurrencyAndResolveReentry() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");

        // 1. Overlapping restricted zones Z-04 + Z-05 at (32.6, 174.8) -> 2 alerts, 2 audits, 2
        // outbox.
        String overlapLine =
                reportJson("r3-overlap", "AST-301", "2026-11-02T06:00:01.000Z", 32.6, 174.8);
        postBatch(ingestToken, NDJSON, overlapLine);

        List<String> overlapZones =
                jdbcTemplate.queryForList(
                        "SELECT zone_id FROM alerts WHERE asset_id = 'AST-301' ORDER BY zone_id",
                        String.class);
        assertThat(overlapZones).containsExactly("Z-04", "Z-05");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT zone_ids FROM asset_current WHERE asset_id = 'AST-301'",
                                String.class))
                .isEqualTo("[\"Z-04\",\"Z-05\"]");

        // 2. Advisory zone Z-09 at (40.8, 169.9) -> 0 alerts, zone_ids tracks ["Z-09"].
        String advisoryLine =
                reportJson("r3-advisory", "AST-302", "2026-11-02T06:00:01.000Z", 40.8, 169.9);
        postBatch(ingestToken, NDJSON, advisoryLine);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM alerts WHERE asset_id = 'AST-302'",
                                Integer.class))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT zone_ids FROM asset_current WHERE asset_id = 'AST-302'",
                                String.class))
                .isEqualTo("[\"Z-09\"]");

        // 3. 8 concurrent threads race on AST-303 entering Z-01 (38.3, 168.4) + shuffled
        // multi-asset locks.
        int threads = 8;
        runConcurrently(
                threads,
                t -> {
                    List<String> lines = new ArrayList<>();
                    List<String> sharedAssets =
                            new ArrayList<>(
                                    List.of("AST-303", "AST-304", "AST-305", "AST-306", "AST-307"));
                    Collections.shuffle(sharedAssets);
                    for (int idx = 0; idx < sharedAssets.size(); idx++) {
                        String aid = sharedAssets.get(idx);
                        lines.add(
                                reportJson(
                                        "r3-race-" + t + "-" + aid,
                                        aid,
                                        "2026-11-02T06:00:0" + (t + 1) + ".000Z",
                                        38.3,
                                        168.4));
                    }
                    ResponseEntity<BatchResultResponse> resp =
                            postBatch(ingestToken, NDJSON, String.join("\n", lines));
                    assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
                    return resp.getBody();
                });

        // Strictly 1 active alert per (asset, Z-01) with matching 1 OPENED audit & 1 outbox row.
        for (String aid : List.of("AST-303", "AST-304", "AST-305", "AST-306", "AST-307")) {
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "SELECT count(*) FROM alerts WHERE asset_id = ? AND zone_id = 'Z-01' AND status = 'OPEN'",
                                    Integer.class,
                                    aid))
                    .isEqualTo(1);
        }
        Integer totalOpenedAudits =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM alert_audit WHERE action = 'OPENED' AND actor = 'system' AND from_status IS NULL AND to_status = 'OPEN'",
                        Integer.class);
        Integer totalAlerts =
                jdbcTemplate.queryForObject("SELECT count(*) FROM alerts", Integer.class);
        Integer totalOutbox =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM alert_outbox WHERE event_type = 'OPENED'",
                        Integer.class);
        assertThat(totalAlerts)
                .isEqualTo(7); // 2 (Z-04, Z-05 on AST-301) + 5 (Z-01 on AST-303..307)
        assertThat(totalOpenedAudits).isEqualTo(7);
        assertThat(totalOutbox).isEqualTo(7);

        // 4. Staying inside Z-01 after RESOLVED does NOT re-alert; exit + re-entry DOES open a new
        // alert.
        jdbcTemplate.update(
                "UPDATE alerts SET status = 'RESOLVED', resolved_by = 'op01', resolved_at = now(), resolution_note = 'Cleared' WHERE asset_id = 'AST-303'");

        String stayInside =
                reportJson("r3-stay", "AST-303", "2026-11-02T06:05:00.000Z", 38.35, 168.45);
        postBatch(ingestToken, NDJSON, stayInside);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM alerts WHERE asset_id = 'AST-303'",
                                Integer.class))
                .isEqualTo(1);

        String exitZone = reportJson("r3-exit", "AST-303", "2026-11-02T06:06:00.000Z", 10.0, 10.0);
        postBatch(ingestToken, NDJSON, exitZone);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT zone_ids FROM asset_current WHERE asset_id = 'AST-303'",
                                String.class))
                .isEqualTo("[]");

        String reenterZone =
                reportJson("r3-reenter", "AST-303", "2026-11-02T06:07:00.000Z", 38.3, 168.4);
        postBatch(ingestToken, NDJSON, reenterZone);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM alerts WHERE asset_id = 'AST-303' AND status = 'OPEN'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM alerts WHERE asset_id = 'AST-303'",
                                Integer.class))
                .isEqualTo(2);
    }

    @Test
    void r6MixedBatchIsolationAndStatsAndMetricsMatchGroundTruth() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        String operatorToken = login("op01", "test-operator-password");

        String longGarbage = "{\"bad\":\"" + "a".repeat(5000) + "\"";
        String batch =
                String.join(
                        "\n",
                        "", // blank line should not affect 1-based non-empty line numbers
                        reportJson("r6-ok-1", "AST-601", "2026-11-02T06:00:01.000Z", 38.3, 168.4),
                        "\"heartbeat\"", // line 2: MALFORMED_JSON
                        "{\"reportId\":\"r6-miss\",\"assetId\":\"AST-601\",\"observedAt\":\"2026-11-02T06:00:02.000Z\",\"lat\":10.0,\"lon\":\"\"}", // line 3: MISSING_FIELD
                        "{\"reportId\":\"r6-coord\",\"assetId\":\"AST-601\",\"observedAt\":\"2026-11-02T06:00:02.000Z\",\"lat\":\"34.5\",\"lon\":170.0}", // line 4: INVALID_COORDINATE
                        "{\"reportId\":\"r6-ts\",\"assetId\":\"AST-601\",\"observedAt\":1730527205120,\"lat\":10.0,\"lon\":10.0}", // line 5: INVALID_TIMESTAMP
                        "{\"reportId\":\"r6-id\",\"assetId\":\" AST-601\",\"observedAt\":\"2026-11-02T06:00:02.000Z\",\"lat\":10.0,\"lon\":10.0}", // line 6: INVALID_FIELD
                        longGarbage + "\u0000", // line 7: MALFORMED_JSON + >4096 chars + null byte
                        "   ", // blank whitespace line
                        "{\"reportId\":\"r6-anom\",\"assetId\":\"AST-602\",\"observedAt\":\"1970-01-01T00:00:00Z\",\"lat\":0.0,\"lon\":0.0,\"speedKn\":-2.5,\"headingDeg\":400.0,\"altM\":500}", // line 8: valid anomaly
                        reportJson(
                                "r6-ok-1",
                                "AST-601",
                                "2026-11-02T06:00:09.000Z",
                                10.0,
                                10.0) // line 9: in-batch duplicate
                        );

        ResponseEntity<BatchResultResponse> response = postBatch(ingestToken, NDJSON, batch);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        BatchResultResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.received()).isEqualTo(9);
        assertThat(body.accepted()).isEqualTo(2);
        assertThat(body.duplicates()).isEqualTo(1);
        assertThat(body.rejected()).isEqualTo(6);
        assertThat(body.rejections())
                .extracting(
                        BatchResultResponse.BatchRejectionItem::line,
                        BatchResultResponse.BatchRejectionItem::code)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(2, "MALFORMED_JSON"),
                        org.assertj.core.groups.Tuple.tuple(3, "MISSING_FIELD"),
                        org.assertj.core.groups.Tuple.tuple(4, "INVALID_COORDINATE"),
                        org.assertj.core.groups.Tuple.tuple(5, "INVALID_TIMESTAMP"),
                        org.assertj.core.groups.Tuple.tuple(6, "INVALID_FIELD"),
                        org.assertj.core.groups.Tuple.tuple(7, "MALFORMED_JSON"));

        // Rejected reports persisted & safely truncated <= 4096 chars
        List<Integer> rawLengths =
                jdbcTemplate.queryForList(
                        "SELECT length(raw_line) FROM rejected_reports ORDER BY id", Integer.class);
        assertThat(rawLengths).hasSize(6);
        assertThat(rawLengths.get(5)).isEqualTo(4096);

        // Stats match ground truth
        ResponseEntity<StatsResponse> statsResp = getStats(operatorToken);
        assertThat(statsResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        StatsResponse stats = statsResp.getBody();
        assertThat(stats).isNotNull();
        assertThat(stats.received()).isEqualTo(9);
        assertThat(stats.accepted()).isEqualTo(2);
        assertThat(stats.duplicates()).isEqualTo(1);
        assertThat(stats.rejected()).isEqualTo(6);
        assertThat(stats.assets()).isEqualTo(2);
        assertThat(stats.alerts().open()).isEqualTo(1);
        assertThat(stats.alerts().claimed()).isZero();
        assertThat(stats.alerts().resolved()).isZero();

        // Prometheus metrics recorded
        String prometheus =
                restTemplate.getForObject(
                        "http://localhost:" + managementPort + "/actuator/prometheus",
                        String.class);
        assertThat(prometheus)
                .contains("telemetry_ingest_lines_total")
                .contains("telemetry_ingest_anomalies_total")
                .contains("telemetry_ingest_batch_duration_seconds");
    }

    @Test
    void r6NulCharactersInValidJsonAreRejectedWithoutFailingTheBatch() {
        String ingestToken = login("feed", "test-ingest-password");
        // JSON \u0000 escapes decode to U+0000, which PostgreSQL text columns cannot store.
        String batch =
                String.join(
                        "\n",
                        reportJson("r6-nul-ok", "AST-610", "2026-11-02T06:00:01.000Z", 10.0, 10.0),
                        "{\"reportId\":\"r6-nul\\u0000\",\"assetId\":\"AST-611\",\"observedAt\":\"2026-11-02T06:00:01.000Z\",\"lat\":10.0,\"lon\":10.0}",
                        "{\"reportId\":\"r6-nul-src\",\"assetId\":\"AST-612\",\"observedAt\":\"2026-11-02T06:00:01.000Z\",\"lat\":10.0,\"lon\":10.0,\"source\":\"SAT\\u0000\"}");

        ResponseEntity<BatchResultResponse> response = postBatch(ingestToken, NDJSON, batch);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        BatchResultResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.accepted()).isEqualTo(1);
        assertThat(body.rejected()).isEqualTo(2);
        assertThat(body.rejections())
                .extracting(BatchResultResponse.BatchRejectionItem::code)
                .containsOnly("INVALID_FIELD");
        assertThat(jdbcTemplate.queryForList("SELECT report_id FROM reports", String.class))
                .containsExactly("r6-nul-ok");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM rejected_reports", Integer.class))
                .isEqualTo(2);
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

    private ResponseEntity<BatchResultResponse> postBatch(
            String bearerToken, MediaType contentType, String body) {
        HttpHeaders headers = new HttpHeaders();
        if (bearerToken != null) {
            headers.setBearerAuth(bearerToken);
        }
        headers.setContentType(contentType);
        return restTemplate.exchange(
                url("/api/v1/reports/batch"),
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                BatchResultResponse.class);
    }

    private ResponseEntity<String> postBatchRaw(
            String bearerToken, MediaType contentType, String body) {
        HttpHeaders headers = new HttpHeaders();
        if (bearerToken != null) {
            headers.setBearerAuth(bearerToken);
        }
        headers.setContentType(contentType);
        return restTemplate.exchange(
                url("/api/v1/reports/batch"),
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                String.class);
    }

    private ResponseEntity<StatsResponse> getStats(String bearerToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearerToken);
        return restTemplate.exchange(
                url("/api/v1/stats"),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                StatsResponse.class);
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
