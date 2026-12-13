package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import com.geofence.telemetry.service.ZoneService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.algorithm.Orientation;
import org.locationtech.jts.geom.Coordinate;
import org.springframework.beans.factory.annotation.Autowired;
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
@Testcontainers
class ZoneIntegrationTest {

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

    @Autowired private ZoneService zoneService;

    @BeforeEach
    void configureHttpClient() {
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void zonesEndpointEnforcesRbacAndReturnsNormalizedGeometries() throws Exception {
        // Unauthenticated -> 401
        ResponseEntity<String> anon = restTemplate.getForEntity(url("/api/v1/zones"), String.class);
        assertProblem(anon, 401, "UNAUTHENTICATED");

        // INGEST role -> 403
        String ingestToken = login("feed", "test-ingest-password");
        ResponseEntity<String> ingestResp = exchangeGet("/api/v1/zones", ingestToken);
        assertProblem(ingestResp, 403, "FORBIDDEN");

        // SUPERVISOR role -> 200
        String supervisorToken = login("sup01", "test-supervisor-password");
        ResponseEntity<String> supervisorResp = exchangeGet("/api/v1/zones", supervisorToken);
        assertThat(supervisorResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        // OPERATOR role -> 200 with 12 normalized zones
        String operatorToken = login("op01", "test-operator-password");
        ResponseEntity<String> operatorResp = exchangeGet("/api/v1/zones", operatorToken);
        assertThat(operatorResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        JsonNode root = objectMapper.readTree(operatorResp.getBody());
        JsonNode items = root.get("items");
        assertThat(items).isNotNull();
        assertThat(items.isArray()).isTrue();
        assertThat(items).hasSize(12);

        List<String> zoneIds = new ArrayList<>();
        JsonNode z02 = null;
        JsonNode z03 = null;
        JsonNode z08 = null;
        for (JsonNode item : items) {
            String zoneId = item.path("zoneId").asText();
            zoneIds.add(zoneId);
            assertThat(item.path("name").asText()).isNotBlank();
            assertThat(item.path("zoneClass").asText()).isIn("RESTRICTED", "ADVISORY");
            // geometry must be a parsed JSON object, not a string
            assertThat(item.get("geometry").isObject()).isTrue();

            if ("Z-02".equals(zoneId)) {
                z02 = item;
            } else if ("Z-03".equals(zoneId)) {
                z03 = item;
            } else if ("Z-08".equals(zoneId)) {
                z08 = item;
            }
        }

        assertThat(zoneIds)
                .containsExactly(
                        "Z-01", "Z-02", "Z-03", "Z-04", "Z-05", "Z-06", "Z-07", "Z-08", "Z-09",
                        "Z-10", "Z-11", "Z-12");

        // Z-02 exterior ring is CCW
        assertThat(z02).isNotNull();
        assertThat(z02.path("geometry").path("type").asText()).isEqualTo("Polygon");
        assertThat(isRingCcw(z02.path("geometry").path("coordinates").get(0))).isTrue();

        // Z-03 preserves outer CCW ring and inner CW hole
        assertThat(z03).isNotNull();
        assertThat(z03.path("geometry").path("coordinates")).hasSize(2);
        assertThat(isRingCcw(z03.path("geometry").path("coordinates").get(0))).isTrue();
        assertThat(isRingCcw(z03.path("geometry").path("coordinates").get(1))).isFalse();

        // Z-08 is split into a 2-polygon MultiPolygon without antimeridian wrap jumps
        assertThat(z08).isNotNull();
        assertThat(z08.path("geometry").path("type").asText()).isEqualTo("MultiPolygon");
        JsonNode z08Polys = z08.path("geometry").path("coordinates");
        assertThat(z08Polys).hasSize(2);
        for (JsonNode poly : z08Polys) {
            JsonNode ring = poly.get(0);
            assertThat(isRingCcw(ring)).isTrue();
            for (int i = 0; i < ring.size() - 1; i++) {
                double lon1 = ring.get(i).get(0).asDouble();
                double lon2 = ring.get(i + 1).get(0).asDouble();
                assertThat(lon1).isBetween(-180.0, 180.0);
                assertThat(Math.abs(lon2 - lon1)).isLessThanOrEqualTo(180.0);
            }
        }
    }

    @Test
    void concurrentStartupSeedingIsIdempotent() throws Exception {
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(
                        executor.submit(
                                () -> {
                                    ready.countDown();
                                    try {
                                        start.await();
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                        throw new IllegalStateException(ex);
                                    }
                                    zoneService.seedZones();
                                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        Integer count = jdbcTemplate.queryForObject("SELECT count(*) FROM zones", Integer.class);
        assertThat(count).isEqualTo(12);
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

    private ResponseEntity<String> exchangeGet(String path, String bearerToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearerToken);
        return restTemplate.exchange(
                url(path), HttpMethod.GET, new HttpEntity<>(headers), String.class);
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

    private static boolean isRingCcw(JsonNode ringNode) {
        List<Coordinate> coords = new ArrayList<>(ringNode.size());
        for (JsonNode pt : ringNode) {
            coords.add(new Coordinate(pt.get(0).asDouble(), pt.get(1).asDouble()));
        }
        return Orientation.isCCW(coords.toArray(Coordinate[]::new));
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
