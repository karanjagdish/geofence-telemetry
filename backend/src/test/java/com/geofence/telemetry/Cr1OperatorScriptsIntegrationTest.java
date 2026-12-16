package com.geofence.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * Runs the operator scripts in deploy/sql with real psql, in the order INSTALL.md and docs/CR-1.md
 * give them, against a database that starts on the v1.0.0 schema.
 */
@Testcontainers
class Cr1OperatorScriptsIntegrationTest {

    private static final Path SQL_DIR = Path.of("..", "deploy", "sql");

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("geofence")
                    .withUsername("geofence")
                    .withPassword("geofence-test-pw");

    @Test
    void expandBackfillContractAndRollbackRunInOrderAndAreRerunnable() throws Exception {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("1")
                .load()
                .migrate();

        // v1.0.0 history: no source_type column yet.
        jdbc.update(
                """
                INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, source, received_at)
                VALUES ('old-sat', 'AST-001', now(), 1, 1, 'SAT-1', now()),
                       ('old-gnd', 'AST-001', now(), 1, 1, 'GND-2', now()),
                       ('old-mob', 'AST-002', now(), 1, 1, 'MOB-3', now()),
                       ('old-xyz', 'AST-002', now(), 1, 1, 'XYZ-9', now()),
                       ('old-none', 'AST-003', now(), 1, 1, NULL, now())
                """);
        jdbc.update(
                """
                INSERT INTO asset_current (asset_id, report_id, observed_at, lat, lon, source, zone_ids, updated_at)
                VALUES ('AST-001', 'old-gnd', now(), 1, 1, 'GND-2', '[]', now()),
                       ('AST-002', 'old-xyz', now(), 1, 1, 'XYZ-9', '[]', now())
                """);

        runScript("cr1-1-expand.sql");
        runScript("cr1-1-expand.sql");
        assertThat(
                        jdbc.queryForObject(
                                """
                                SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
                                WHERE c.relname = 'idx_reports_asset_source_type_observed_report'
                                """,
                                Boolean.class))
                .isTrue();

        // The first v1.1.0 instance starts: V2 must succeed on the already expanded schema.
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        // Mixed-version window: v1.0.0 keeps writing NULL and moves AST-001 in place, leaving
        // the SATELLITE value a v1.1.0 write had set.
        jdbc.update(
                "INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, source, received_at)"
                        + " VALUES ('mixed-v1', 'AST-003', now(), 1, 1, 'GND-5', now())");
        jdbc.update(
                "INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, source, source_type, received_at)"
                        + " VALUES ('mixed-v11', 'AST-003', now(), 1, 1, 'SAT-5', 'SATELLITE', now())");
        jdbc.update(
                "UPDATE asset_current SET source = 'GND-7', source_type = 'SATELLITE' WHERE asset_id = 'AST-001'");

        runScript("cr1-2-backfill.sql");
        runScript("cr1-2-backfill.sql");
        List<Map<String, Object>> reports =
                jdbc.queryForList("SELECT report_id, source_type FROM reports ORDER BY report_id");
        assertThat(reports)
                .extracting(r -> r.get("report_id") + "=" + r.get("source_type"))
                .containsExactly(
                        "mixed-v1=GROUND",
                        "mixed-v11=SATELLITE",
                        "old-gnd=GROUND",
                        "old-mob=MOBILE",
                        "old-none=UNKNOWN",
                        "old-sat=SATELLITE",
                        "old-xyz=UNKNOWN");
        assertThat(
                        jdbc.queryForList(
                                "SELECT asset_id || '=' || source_type FROM asset_current ORDER BY asset_id",
                                String.class))
                .containsExactly("AST-001=GROUND", "AST-002=UNKNOWN");

        runScript("cr1-3-contract.sql");
        runScript("cr1-3-contract.sql");
        assertThat(sourceTypeNullability(jdbc)).containsOnly("NO");
        assertThat(
                        jdbc.queryForList(
                                "SELECT conname || '=' || convalidated FROM pg_constraint"
                                        + " WHERE conname LIKE 'chk_%source_type%' ORDER BY conname",
                                String.class))
                .containsExactly(
                        "chk_asset_current_source_type=true", "chk_reports_source_type=true");
        assertThatThrownBy(() -> insertV1Report(jdbc, "after-contract"))
                .isInstanceOf(DataIntegrityViolationException.class);

        runScript("cr1-3-contract-rollback.sql");
        assertThat(sourceTypeNullability(jdbc)).containsOnly("YES");
        insertV1Report(jdbc, "after-rollback");
    }

    private static void runScript(String name) throws Exception {
        String inContainer = "/tmp/" + name;
        POSTGRES.copyFileToContainer(MountableFile.forHostPath(SQL_DIR.resolve(name)), inContainer);
        ExecResult result =
                POSTGRES.execInContainer(
                        "psql",
                        "-X",
                        "-v",
                        "ON_ERROR_STOP=1",
                        "-U",
                        POSTGRES.getUsername(),
                        "-d",
                        POSTGRES.getDatabaseName(),
                        "-f",
                        inContainer);
        assertThat(result.getExitCode()).as(name + ": " + result.getStderr()).isZero();
    }

    private static List<String> sourceTypeNullability(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT is_nullable FROM information_schema.columns WHERE column_name = 'source_type'",
                String.class);
    }

    private static void insertV1Report(JdbcTemplate jdbc, String reportId) {
        jdbc.update(
                "INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, received_at)"
                        + " VALUES (?, 'AST-009', now(), 1, 1, now())",
                reportId);
    }
}
