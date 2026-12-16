package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.BatchResultResponse;
import com.geofence.telemetry.controller.dto.LiveAssetPositionResponse;
import com.geofence.telemetry.controller.dto.LiveAssetsResponse;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import com.geofence.telemetry.service.AlertOutboxSseService;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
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
class LiveSyncIntegrationTest {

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

    @Autowired private AlertOutboxSseService alertOutboxSseService;

    @BeforeEach
    void setUp() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        jdbcTemplate.execute(
                "TRUNCATE TABLE alert_audit, alert_outbox, alerts, asset_current, reports, rejected_reports RESTART IDENTITY");
        jdbcTemplate.update(
                "UPDATE ingest_stats_buckets SET received = 0, accepted = 0, duplicates = 0, rejected = 0");
    }

    @Test
    void liveAssetsSupportsSnapshotDeltaAntimeridianTruncatedAndValidation() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        String operatorToken = login("op01", "test-operator-password");
        String supervisorToken = login("sup01", "test-supervisor-password");

        // Auth & RBAC checks
        assertProblem(
                restTemplate.getForEntity(
                        url("/api/v1/live/assets?bbox=167,30,175,40"), String.class),
                401,
                "UNAUTHENTICATED");
        assertProblem(getLiveAssetsRaw(ingestToken, "bbox=167,30,175,40"), 403, "FORBIDDEN");

        // Validation checks -> 400 VALIDATION_FAILED
        assertProblem(getLiveAssetsRaw(operatorToken, ""), 400, "VALIDATION_FAILED");
        assertProblem(getLiveAssetsRaw(operatorToken, "bbox=167,30,175"), 400, "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=NaN,30,175,40"), 400, "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,-91,175,40"), 400, "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,41,175,40"), 400, "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=181,30,175,40"), 400, "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,30,175,40&since=not-a-timestamp"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,30,175,40&since=2026-11-02T06:00:00"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,30,175,40&since="),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,30,175,40&limit=0"),
                400,
                "VALIDATION_FAILED");
        assertProblem(
                getLiveAssetsRaw(operatorToken, "bbox=167,30,175,40&limit=5001"),
                400,
                "VALIDATION_FAILED");

        // Seed initial assets:
        // AST-001: inside Z-01 (38.3, 168.4) -> inside normal bbox
        // AST-002: inside normal bbox (35.0, 170.0), null optional fields
        // AST-003: inside normal bbox (31.5, 172.0)
        // AST-004: inside antimeridian Z-08 west (34.5, 179.5)
        // AST-005: inside antimeridian Z-08 east (34.5, -179.5)
        // AST-006: outside both bboxes (34.5, -170.0)
        String batch1 =
                String.join(
                        "\n",
                        reportJson("r-live-3", "AST-003", "2026-11-02T06:00:00Z", 31.5, 172.0),
                        reportJson("r-live-1", "AST-001", "2026-11-02T06:00:00Z", 38.3, 168.4),
                        "{\"reportId\":\"r-live-2\",\"assetId\":\"AST-002\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":35.0,\"lon\":170.0}",
                        reportJson("r-live-4", "AST-004", "2026-11-02T06:00:00Z", 34.5, 179.5),
                        reportJson("r-live-5", "AST-005", "2026-11-02T06:00:00Z", 34.5, -179.5),
                        reportJson("r-live-6", "AST-006", "2026-11-02T06:00:00Z", 34.5, -170.0));
        ResponseEntity<BatchResultResponse> ingest1 = postBatch(ingestToken, batch1);
        assertThat(ingest1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ingest1.getBody().accepted()).isEqualTo(6);

        // Full snapshot on normal bbox
        ResponseEntity<LiveAssetsResponse> snapResp =
                getLiveAssets(operatorToken, "bbox=167.0,30.0,175.0,40.0");
        assertThat(snapResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        LiveAssetsResponse snap = snapResp.getBody();
        assertThat(snap).isNotNull();
        assertThat(snap.snapshot()).isTrue();
        assertThat(snap.truncated()).isFalse();
        assertThat(snap.serverTime()).isNotNull();
        assertThat(snap.cursor()).isNotNull();
        assertThat(snap.items())
                .extracting(LiveAssetPositionResponse::assetId)
                .containsExactly("AST-001", "AST-002", "AST-003");

        LiveAssetPositionResponse ast1 = snap.items().get(0);
        assertThat(ast1.kind()).isEqualTo("SURFACE");
        assertThat(ast1.reportId()).isEqualTo("r-live-1");
        assertThat(ast1.speedKn()).isEqualTo(12.5);
        assertThat(ast1.headingDeg()).isEqualTo(180.0);
        assertThat(ast1.source()).isEqualTo("SAT-1");
        assertThat(ast1.zoneIds()).containsExactly("Z-01");
        assertThat(ast1.updatedAt()).isNotNull();

        LiveAssetPositionResponse ast2 = snap.items().get(1);
        assertThat(ast2.kind()).isNull();
        assertThat(ast2.speedKn()).isNull();
        assertThat(ast2.headingDeg()).isNull();
        assertThat(ast2.source()).isNull();
        assertThat(ast2.zoneIds()).isEmpty();

        // The API cursor has millisecond precision while updated_at keeps microseconds, so rows
        // from the cursor's own millisecond may repeat (clients key by asset). Age the snapshot
        // rows so "nothing changed since the cursor" is deterministic.
        jdbcTemplate.update("UPDATE asset_current SET updated_at = updated_at - interval '1 hour'");

        // Delta query with cursor -> empty
        ResponseEntity<LiveAssetsResponse> emptyDelta =
                getLiveAssets(
                        supervisorToken,
                        "bbox=167.0,30.0,175.0,40.0&since=" + snap.cursor().toString());
        assertThat(emptyDelta.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptyDelta.getBody()).isNotNull();
        assertThat(emptyDelta.getBody().snapshot()).isFalse();
        assertThat(emptyDelta.getBody().items()).isEmpty();

        // Update AST-002 (inside normal bbox) and AST-006 (outside)
        Thread.sleep(20);
        String batch2 =
                String.join(
                        "\n",
                        reportJson("r-live-2b", "AST-002", "2026-11-02T06:01:00Z", 35.1, 170.1),
                        reportJson("r-live-6b", "AST-006", "2026-11-02T06:01:00Z", 34.6, -170.1));
        assertThat(postBatch(ingestToken, batch2).getBody().accepted()).isEqualTo(2);

        ResponseEntity<LiveAssetsResponse> deltaResp =
                getLiveAssets(
                        operatorToken,
                        "bbox=167.0,30.0,175.0,40.0&since=" + snap.cursor().toString());
        assertThat(deltaResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deltaResp.getBody()).isNotNull();
        assertThat(deltaResp.getBody().snapshot()).isFalse();
        assertThat(deltaResp.getBody().truncated()).isFalse();
        assertThat(deltaResp.getBody().items())
                .extracting(LiveAssetPositionResponse::assetId)
                .containsExactly("AST-002");
        assertThat(deltaResp.getBody().items().get(0).reportId()).isEqualTo("r-live-2b");

        // A slower ingest transaction commits after that cursor was handed out, with updated_at
        // stamped 1 s before it. The next delta must still return it and keep the cursor.
        Instant deltaCursor = deltaResp.getBody().cursor();
        jdbcTemplate.update(
                "UPDATE asset_current SET updated_at = ?::timestamptz WHERE asset_id = 'AST-003'",
                deltaCursor.minusSeconds(1).toString());
        LiveAssetsResponse lateCommit =
                getLiveAssets(
                                operatorToken,
                                "bbox=167.0,30.0,175.0,40.0&since=" + deltaCursor.toString())
                        .getBody();
        assertThat(lateCommit).isNotNull();
        assertThat(lateCommit.items())
                .extracting(LiveAssetPositionResponse::assetId)
                .contains("AST-003");
        assertThat(lateCommit.cursor()).isEqualTo(deltaCursor);

        // Antimeridian bbox (minLon > maxLon)
        ResponseEntity<LiveAssetsResponse> antiResp =
                getLiveAssets(operatorToken, "bbox=175.0,32.0,-175.0,38.0");
        assertThat(antiResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(antiResp.getBody()).isNotNull();
        assertThat(antiResp.getBody().items())
                .extracting(LiveAssetPositionResponse::assetId)
                .containsExactly("AST-004", "AST-005");

        // Truncated flag with limit=2 on normal bbox (3 assets)
        ResponseEntity<LiveAssetsResponse> truncResp =
                getLiveAssets(operatorToken, "bbox=167.0,30.0,175.0,40.0&limit=2");
        assertThat(truncResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(truncResp.getBody()).isNotNull();
        assertThat(truncResp.getBody().truncated()).isTrue();
        assertThat(truncResp.getBody().items())
                .extracting(LiveAssetPositionResponse::assetId)
                .containsExactly("AST-001", "AST-002");
    }

    @Test
    void liveEventsStreamsAlertsReplaysLastEventIdSendsResyncAndPrunesOldRows() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        String operatorToken = login("op01", "test-operator-password");

        // Auth & RBAC on /api/v1/live/events
        assertProblem(
                restTemplate.getForEntity(url("/api/v1/live/events"), String.class),
                401,
                "UNAUTHENTICATED");
        HttpHeaders ingestHeaders = new HttpHeaders();
        ingestHeaders.setBearerAuth(ingestToken);
        assertProblem(
                restTemplate.exchange(
                        url("/api/v1/live/events"),
                        HttpMethod.GET,
                        new HttpEntity<>(ingestHeaders),
                        String.class),
                403,
                "FORBIDDEN");

        HttpClient httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        // 1. Open live SSE stream and receive live alert from batch ingest
        long seq1;
        try (SseStreamHandle stream1 = openSseStream(httpClient, operatorToken, null)) {
            assertThat(stream1.awaitConnectedComment(5)).isTrue();

            // Check Prometheus gauges while connected
            String metrics =
                    restTemplate.getForObject(
                            "http://localhost:" + managementPort + "/actuator/prometheus",
                            String.class);
            assertThat(metrics).contains("sse_connections_active");
            assertThat(metrics).contains("alerts_outbox_lag");

            // Ingest report entering Z-01 -> opens alert + writes alert_outbox
            String breach1 =
                    reportJson("r-sse-1", "AST-SSE-1", "2026-11-02T06:00:00Z", 38.3, 168.4);
            assertThat(postBatch(ingestToken, breach1).getBody().accepted()).isEqualTo(1);

            String expectedAlertId1 =
                    jdbcTemplate.queryForObject(
                            "SELECT alert_id FROM alerts WHERE asset_id = 'AST-SSE-1'",
                            String.class);
            assertThat(expectedAlertId1).isNotBlank();

            SseFrame frame1 = stream1.nextFrame(5);
            assertThat(frame1).isNotNull();
            assertThat(frame1.event()).isEqualTo("alert");
            assertThat(frame1.id()).isNotBlank();
            seq1 = Long.parseLong(frame1.id());

            JsonNode payload1 = objectMapper.readTree(frame1.data());
            assertThat(payload1.path("seq").asLong()).isEqualTo(seq1);
            assertThat(payload1.path("alertId").asText()).isEqualTo(expectedAlertId1);
            assertThat(payload1.path("eventType").asText()).isEqualTo("OPENED");
            assertThat(payload1.path("createdAt").asText()).isNotBlank();
        }

        // 2. While disconnected, trigger 2 more alerts (Z-02 and Z-04)
        String breach2 = reportJson("r-sse-2", "AST-SSE-2", "2026-11-02T06:01:00Z", 35.4, 171.0);
        String breach3 = reportJson("r-sse-3", "AST-SSE-3", "2026-11-02T06:02:00Z", 32.4, 174.5);
        assertThat(postBatch(ingestToken, breach2 + "\n" + breach3).getBody().accepted())
                .isEqualTo(2);

        String alertId2 =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-SSE-2'", String.class);
        String alertId3 =
                jdbcTemplate.queryForObject(
                        "SELECT alert_id FROM alerts WHERE asset_id = 'AST-SSE-3'", String.class);

        // Reconnect with Last-Event-ID = seq1 -> must replay missed events in order
        try (SseStreamHandle stream2 =
                openSseStream(httpClient, operatorToken, Long.toString(seq1))) {
            assertThat(stream2.awaitConnectedComment(5)).isTrue();

            SseFrame replay1 = stream2.nextFrame(5);
            SseFrame replay2 = stream2.nextFrame(5);
            assertThat(replay1).isNotNull();
            assertThat(replay2).isNotNull();

            long rSeq1 = Long.parseLong(replay1.id());
            long rSeq2 = Long.parseLong(replay2.id());
            assertThat(rSeq1).isGreaterThan(seq1);
            assertThat(rSeq2).isGreaterThan(rSeq1);

            JsonNode p2 = objectMapper.readTree(replay1.data());
            JsonNode p3 = objectMapper.readTree(replay2.data());
            assertThat(p2.path("alertId").asText()).isEqualTo(alertId2);
            assertThat(p3.path("alertId").asText()).isEqualTo(alertId3);
        }

        // 3. Last-Event-ID older than retained outbox rows -> emits event: resync
        jdbcTemplate.update("DELETE FROM alert_outbox WHERE seq <= ?", seq1);
        try (SseStreamHandle stream3 =
                openSseStream(httpClient, operatorToken, Long.toString(seq1))) {
            assertThat(stream3.awaitConnectedComment(5)).isTrue();
            SseFrame resyncFrame = stream3.nextFrame(5);
            assertThat(resyncFrame).isNotNull();
            assertThat(resyncFrame.event()).isEqualTo("resync");
            assertThat(resyncFrame.data()).contains("resync");
        }

        // 4. Last-Event-ID more than 500 rows behind -> emits event: resync
        jdbcTemplate.execute("DELETE FROM alert_outbox");
        jdbcTemplate.update(
                "INSERT INTO alert_outbox (alert_id, event_type, created_at) VALUES ('base-alert', 'OPENED', now())");
        long baseSeq = jdbcTemplate.queryForObject("SELECT MAX(seq) FROM alert_outbox", Long.class);
        jdbcTemplate.update(
                "INSERT INTO alert_outbox (alert_id, event_type, created_at) SELECT 'bulk-' || i, 'OPENED', now() FROM generate_series(1, 505) AS s(i)");
        try (SseStreamHandle stream4 =
                openSseStream(httpClient, operatorToken, Long.toString(baseSeq))) {
            assertThat(stream4.awaitConnectedComment(5)).isTrue();
            SseFrame resyncFrame = stream4.nextFrame(5);
            assertThat(resyncFrame).isNotNull();
            assertThat(resyncFrame.event()).isEqualTo("resync");
            assertThat(resyncFrame.data()).contains("resync");
        }

        // 5. Outbox pruning removes rows older than 24h while keeping recent rows
        jdbcTemplate.execute("DELETE FROM alert_outbox");
        Instant oldTimestamp = Instant.now().minus(25, ChronoUnit.HOURS);
        Instant recentTimestamp = Instant.now().minus(1, ChronoUnit.HOURS);
        jdbcTemplate.update(
                "INSERT INTO alert_outbox (alert_id, event_type, created_at) VALUES (?, 'OPENED', ?::timestamptz)",
                "old-alert-1",
                oldTimestamp.toString());
        jdbcTemplate.update(
                "INSERT INTO alert_outbox (alert_id, event_type, created_at) VALUES (?, 'OPENED', ?::timestamptz)",
                "recent-alert-1",
                recentTimestamp.toString());

        alertOutboxSseService.pruneOldOutboxEvents();

        List<String> remainingAlertIds =
                jdbcTemplate.queryForList(
                        "SELECT alert_id FROM alert_outbox ORDER BY seq ASC", String.class);
        assertThat(remainingAlertIds).containsExactly("recent-alert-1");
    }

    private SseStreamHandle openSseStream(
            HttpClient httpClient, String bearerToken, String lastEventId) throws Exception {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder()
                        .uri(URI.create(url("/api/v1/live/events")))
                        .header("Authorization", "Bearer " + bearerToken)
                        .header("Accept", "text/event-stream")
                        .GET();
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<InputStream> response =
                httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        return new SseStreamHandle(response.body());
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

    private ResponseEntity<BatchResultResponse> postBatch(String bearerToken, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearerToken);
        headers.setContentType(NDJSON);
        return restTemplate.exchange(
                url("/api/v1/reports/batch"),
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                BatchResultResponse.class);
    }

    private ResponseEntity<LiveAssetsResponse> getLiveAssets(String bearerToken, String query) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearerToken);
        String suffix = query.isEmpty() ? "" : "?" + query;
        return restTemplate.exchange(
                url("/api/v1/live/assets" + suffix),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                LiveAssetsResponse.class);
    }

    private ResponseEntity<String> getLiveAssetsRaw(String bearerToken, String query) {
        HttpHeaders headers = new HttpHeaders();
        if (bearerToken != null) {
            headers.setBearerAuth(bearerToken);
        }
        String suffix = query.isEmpty() ? "" : "?" + query;
        return restTemplate.exchange(
                url("/api/v1/live/assets" + suffix),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                String.class);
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

    private record SseFrame(String id, String event, String data) {}

    private static final class SseStreamHandle implements AutoCloseable {

        private final InputStream inputStream;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private final Thread readerThread;

        private SseStreamHandle(InputStream inputStream) {
            this.inputStream = inputStream;
            this.readerThread =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (BufferedReader reader =
                                                new BufferedReader(
                                                        new InputStreamReader(
                                                                inputStream,
                                                                StandardCharsets.UTF_8))) {
                                            String line;
                                            while ((line = reader.readLine()) != null) {
                                                lines.offer(line);
                                            }
                                        } catch (Exception ignored) {
                                            // Stream closed.
                                        }
                                    });
        }

        private boolean awaitConnectedComment(long timeoutSeconds) throws InterruptedException {
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (System.nanoTime() < deadlineNanos) {
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                String line = lines.poll(Math.max(1L, remainingMs), TimeUnit.MILLISECONDS);
                if (line != null && line.startsWith(":")) {
                    return true;
                }
            }
            return false;
        }

        private SseFrame nextFrame(long timeoutSeconds) throws InterruptedException {
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            String id = null;
            String event = "message";
            List<String> dataLines = new ArrayList<>();

            while (System.nanoTime() < deadlineNanos) {
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                String line = lines.poll(Math.max(1L, remainingMs), TimeUnit.MILLISECONDS);
                if (line == null) {
                    return null;
                }
                if (line.isEmpty()) {
                    if (!dataLines.isEmpty()) {
                        return new SseFrame(id, event, String.join("\n", dataLines));
                    }
                    event = "message";
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                int colon = line.indexOf(':');
                String field = colon == -1 ? line : line.substring(0, colon);
                String rawVal = colon == -1 ? "" : line.substring(colon + 1);
                String val = rawVal.startsWith(" ") ? rawVal.substring(1) : rawVal;
                switch (field) {
                    case "id" -> id = val;
                    case "event" -> event = val;
                    case "data" -> dataLines.add(val);
                    default -> {}
                }
            }
            return null;
        }

        @Override
        public void close() throws Exception {
            inputStream.close();
            readerThread.interrupt();
        }
    }
}
