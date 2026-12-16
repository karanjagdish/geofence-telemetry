package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability
@Testcontainers
@Import(ScaffoldIntegrationTest.TestRbacController.class)
class ScaffoldIntegrationTest {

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

    @Autowired private JdbcTemplate jdbcTemplate;

    @Autowired private ObjectMapper objectMapper;

    @Autowired private Flyway flyway;

    @Autowired private DataSource dataSource;

    @BeforeEach
    void configureHttpClient() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @TestConfiguration
    @RestController
    static class TestRbacController {

        @GetMapping("/api/v1/alerts/rbac-probe")
        public Map<String, String> operatorOrSupervisorProbe() {
            return Map.of("ok", "operator-or-supervisor");
        }

        @PreAuthorize("hasRole('INGEST')")
        @GetMapping("/api/v1/test-rbac/ingest-only")
        public Map<String, String> ingestOnlyProbe() {
            return Map.of("ok", "ingest");
        }

        @GetMapping("/api/v1/alerts/boom-probe")
        public Map<String, String> boomProbe() {
            throw new IllegalStateException("SELECT password_hash FROM internal_secrets");
        }
    }

    @Test
    void flywayLockTimeoutStaysOnFlywaysOwnConnection() {
        assertThat(flyway.getConfiguration().getInitSql()).contains("lock_timeout");
        assertThat(flyway.getConfiguration().getDataSource()).isNotSameAs(dataSource);
        assertThat(jdbcTemplate.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("0");
    }

    @Test
    void flywayV1MigratedAllTablesBucketsAndPartialActiveAlertIndex() {
        List<String> tables =
                jdbcTemplate.queryForList(
                        """
                        SELECT tablename
                        FROM pg_tables
                        WHERE schemaname = 'public'
                        """,
                        String.class);

        assertThat(tables)
                .contains(
                        "zones",
                        "reports",
                        "asset_current",
                        "alerts",
                        "alert_audit",
                        "alert_outbox",
                        "rejected_reports",
                        "ingest_stats_buckets");

        Integer bucketCount =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM ingest_stats_buckets", Integer.class);
        assertThat(bucketCount).isEqualTo(16);

        // Verify partial unique index uq_alerts_active enforces at most one OPEN/CLAIMED alert
        jdbcTemplate.update(
                """
                INSERT INTO alerts (alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at)
                VALUES ('ALT-1', 'AST-001', 'Z-01', 'OPEN', now(), 'R-1', now())
                """);

        assertThatThrownBy(
                        () ->
                                jdbcTemplate.update(
                                        """
                                        INSERT INTO alerts (alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at)
                                        VALUES ('ALT-2', 'AST-001', 'Z-01', 'CLAIMED', now(), 'R-2', now())
                                        """))
                .isInstanceOf(DuplicateKeyException.class);

        // Multiple RESOLVED alerts for same (asset_id, zone_id) remain allowed
        jdbcTemplate.update(
                """
                INSERT INTO alerts (alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at)
                VALUES ('ALT-3', 'AST-001', 'Z-01', 'RESOLVED', now(), 'R-3', now())
                """);
        jdbcTemplate.update("DELETE FROM alerts WHERE alert_id IN ('ALT-1', 'ALT-3')");
    }

    @Test
    void healthIsPublicAndEchoesRequestId() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "health-req-001");
        ResponseEntity<Map> response =
                restTemplate.exchange(
                        url("/health"), HttpMethod.GET, new HttpEntity<>(headers), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("status", "UP");
        assertThat(response.getHeaders().getFirst("X-Request-Id")).isEqualTo("health-req-001");
    }

    @Test
    void loginIssuesJwtAndRejectsInvalidCredentialsWithRfc9457() throws Exception {
        ResponseEntity<LoginResponse> okResponse =
                restTemplate.postForEntity(
                        url("/api/v1/auth/login"),
                        new LoginRequest("op01", "test-operator-password"),
                        LoginResponse.class);

        assertThat(okResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(okResponse.getBody()).isNotNull();
        assertThat(okResponse.getBody().tokenType()).isEqualTo("Bearer");
        assertThat(okResponse.getBody().expiresInSec()).isEqualTo(28800);
        assertThat(okResponse.getBody().accessToken()).isNotBlank();
        assertThat(okResponse.getBody().user().username()).isEqualTo("op01");
        assertThat(okResponse.getBody().user().role()).isEqualTo("OPERATOR");

        ResponseEntity<String> badPassword =
                restTemplate.postForEntity(
                        url("/api/v1/auth/login"),
                        new LoginRequest("op01", "wrong-password"),
                        String.class);
        assertProblem(badPassword, 401, "UNAUTHENTICATED", "/api/v1/auth/login");

        ResponseEntity<String> unknownUser =
                restTemplate.postForEntity(
                        url("/api/v1/auth/login"),
                        new LoginRequest("nobody", "wrong-password"),
                        String.class);
        assertProblem(unknownUser, 401, "UNAUTHENTICATED", "/api/v1/auth/login");
    }

    @Test
    void rbacEnforces401And403And200WithRfc9457Errors() throws Exception {
        String ingestToken = login("feed", "test-ingest-password");
        String operatorToken = login("op01", "test-operator-password");
        String supervisorToken = login("sup01", "test-supervisor-password");

        // 1. Unauthenticated requests -> 401 UNAUTHENTICATED
        ResponseEntity<String> anonAlerts =
                restTemplate.getForEntity(url("/api/v1/alerts/rbac-probe"), String.class);
        assertProblem(anonAlerts, 401, "UNAUTHENTICATED", "/api/v1/alerts/rbac-probe");

        ResponseEntity<String> anonBatch =
                restTemplate.postForEntity(url("/api/v1/reports/batch"), "{}", String.class);
        assertProblem(anonBatch, 401, "UNAUTHENTICATED", "/api/v1/reports/batch");

        // 2. Wrong role -> 403 FORBIDDEN
        ResponseEntity<String> ingestOnAlerts =
                exchangeWithBearer(
                        "/api/v1/alerts/rbac-probe", HttpMethod.GET, ingestToken, String.class);
        assertProblem(ingestOnAlerts, 403, "FORBIDDEN", "/api/v1/alerts/rbac-probe");

        ResponseEntity<String> operatorOnBatch =
                exchangeWithBearer(
                        "/api/v1/reports/batch", HttpMethod.POST, operatorToken, String.class);
        assertProblem(operatorOnBatch, 403, "FORBIDDEN", "/api/v1/reports/batch");

        ResponseEntity<String> supervisorOnIngestOnly =
                exchangeWithBearer(
                        "/api/v1/test-rbac/ingest-only",
                        HttpMethod.GET,
                        supervisorToken,
                        String.class);
        assertProblem(supervisorOnIngestOnly, 403, "FORBIDDEN", "/api/v1/test-rbac/ingest-only");

        // 3. Permitted roles -> 200 OK
        ResponseEntity<Map> operatorOk =
                exchangeWithBearer(
                        "/api/v1/alerts/rbac-probe", HttpMethod.GET, operatorToken, Map.class);
        assertThat(operatorOk.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> supervisorOk =
                exchangeWithBearer(
                        "/api/v1/alerts/rbac-probe", HttpMethod.GET, supervisorToken, Map.class);
        assertThat(supervisorOk.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> ingestOk =
                exchangeWithBearer(
                        "/api/v1/test-rbac/ingest-only", HttpMethod.GET, ingestToken, Map.class);
        assertThat(ingestOk.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 4. Unknown route -> 404 NOT_FOUND RFC 9457
        ResponseEntity<String> notFound =
                exchangeWithBearer(
                        "/api/v1/alerts/does/not/exist",
                        HttpMethod.GET,
                        operatorToken,
                        String.class);
        assertProblem(notFound, 404, "NOT_FOUND", "/api/v1/alerts/does/not/exist");

        // 5. Internal error never leaks exception message or SQL details
        ResponseEntity<String> internalErr =
                exchangeWithBearer(
                        "/api/v1/alerts/boom-probe", HttpMethod.GET, operatorToken, String.class);
        assertProblem(internalErr, 500, "INTERNAL_ERROR", "/api/v1/alerts/boom-probe");
        assertThat(internalErr.getBody())
                .doesNotContain("SELECT")
                .doesNotContain("internal_secrets");
    }

    @Test
    void actuatorMetricsAndPrometheusExposeOnManagementPort() {
        restTemplate.getForEntity(url("/health"), Map.class);

        ResponseEntity<String> health =
                restTemplate.getForEntity(
                        "http://localhost:" + managementPort + "/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> metrics =
                restTemplate.getForEntity(
                        "http://localhost:" + managementPort + "/actuator/metrics", String.class);
        assertThat(metrics.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> prometheus =
                restTemplate.getForEntity(
                        "http://localhost:" + managementPort + "/actuator/prometheus",
                        String.class);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody())
                .contains("hikaricp_connections")
                .contains("http_server_requests_seconds")
                .contains("quantile=\"0.5\"")
                .contains("quantile=\"0.95\"")
                .contains("quantile=\"0.99\"");

        // Ensure actuator is not exposed anonymously on the public API port
        ResponseEntity<String> publicActuator =
                restTemplate.getForEntity(url("/actuator/prometheus"), String.class);
        assertThat(publicActuator.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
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

    private <T> ResponseEntity<T> exchangeWithBearer(
            String path, HttpMethod method, String token, Class<T> bodyType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(url(path), method, new HttpEntity<>(headers), bodyType);
    }

    private void assertProblem(
            ResponseEntity<String> response, int expectedStatus, String expectedCode, String path)
            throws Exception {
        assertThat(response.getStatusCode().value()).isEqualTo(expectedStatus);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().toString())
                .startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);

        JsonNode json = objectMapper.readTree(response.getBody());
        assertThat(json.path("type").asText()).isEqualTo("about:blank");
        assertThat(json.path("status").asInt()).isEqualTo(expectedStatus);
        assertThat(json.path("code").asText()).isEqualTo(expectedCode);
        assertThat(json.path("title").asText()).isNotBlank();
        assertThat(json.path("instance").asText()).isEqualTo(path);
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
