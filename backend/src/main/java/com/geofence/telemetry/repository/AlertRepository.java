package com.geofence.telemetry.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AlertRepository {

    private static final String SELECT_ALERT_COLUMNS =
            """
            SELECT
                alert_id,
                asset_id,
                zone_id,
                status,
                opened_at,
                trigger_report_id,
                trigger_observed_at,
                claimed_by,
                claimed_at,
                resolved_by,
                resolved_at,
                resolution_note
            FROM alerts
            """;

    private static final String SELECT_ALERT_BY_ID_SQL =
            SELECT_ALERT_COLUMNS + " WHERE alert_id = ?";

    private static final String SELECT_ALERT_BY_ID_FOR_UPDATE_SQL =
            SELECT_ALERT_COLUMNS + " WHERE alert_id = ? FOR UPDATE";

    private static final String UPDATE_CLAIM_ALERT_SQL =
            """
            UPDATE alerts
            SET status = 'CLAIMED',
                claimed_by = ?,
                claimed_at = ?
            WHERE alert_id = ?
            """;

    private static final String UPDATE_RELEASE_ALERT_SQL =
            """
            UPDATE alerts
            SET status = 'OPEN',
                claimed_by = NULL,
                claimed_at = NULL
            WHERE alert_id = ?
            """;

    private static final String UPDATE_RESOLVE_ALERT_SQL =
            """
            UPDATE alerts
            SET status = 'RESOLVED',
                resolved_by = ?,
                resolved_at = ?,
                resolution_note = ?
            WHERE alert_id = ?
            """;

    private static final String INSERT_ALERT_AUDIT_SQL =
            """
            INSERT INTO alert_audit (alert_id, at, actor, action, from_status, to_status)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_ALERT_OUTBOX_SQL =
            """
            INSERT INTO alert_outbox (alert_id, event_type, created_at)
            VALUES (?, ?, ?)
            """;

    private static final String EXISTS_ALERT_SQL =
            """
            SELECT 1
            FROM alerts
            WHERE alert_id = ?
            """;

    // House rule: every list is bounded. 5,000 state changes on one alert is not reachable in
    // normal use, so the cap only guards against a runaway claim/release loop.
    private static final String SELECT_ALERT_AUDIT_SQL =
            """
            SELECT
                at,
                actor,
                action,
                from_status,
                to_status
            FROM alert_audit
            WHERE alert_id = ?
            ORDER BY id ASC
            LIMIT 5000
            """;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public AlertRepository(
            JdbcTemplate jdbcTemplate, NamedParameterJdbcTemplate namedJdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = namedJdbcTemplate;
    }

    public List<AlertRow> findAlerts(
            String status,
            String assetId,
            String zoneId,
            Instant cursorOpenedAt,
            String cursorAlertId,
            int limitPlusOne) {
        StringBuilder sql = new StringBuilder(SELECT_ALERT_COLUMNS).append(" WHERE 1=1");
        MapSqlParameterSource params = new MapSqlParameterSource();

        if (status != null) {
            sql.append(" AND status = :status");
            params.addValue("status", status);
        }
        if (assetId != null) {
            sql.append(" AND asset_id = :assetId");
            params.addValue("assetId", assetId);
        }
        if (zoneId != null) {
            sql.append(" AND zone_id = :zoneId");
            params.addValue("zoneId", zoneId);
        }
        if (cursorOpenedAt != null && cursorAlertId != null) {
            sql.append(" AND (opened_at, alert_id) > (:cursorOpenedAt, :cursorAlertId)");
            params.addValue(
                    "cursorOpenedAt", OffsetDateTime.ofInstant(cursorOpenedAt, ZoneOffset.UTC));
            params.addValue("cursorAlertId", cursorAlertId);
        }

        sql.append(" ORDER BY opened_at ASC, alert_id ASC LIMIT :limitPlusOne");
        params.addValue("limitPlusOne", limitPlusOne);

        return namedJdbcTemplate.query(sql.toString(), params, (rs, rowNum) -> mapAlertRow(rs));
    }

    public Optional<AlertRow> findByAlertId(String alertId) {
        List<AlertRow> rows =
                jdbcTemplate.query(
                        SELECT_ALERT_BY_ID_SQL, (rs, rowNum) -> mapAlertRow(rs), alertId);
        return rows.stream().findFirst();
    }

    public Optional<AlertRow> findByAlertIdForUpdate(String alertId) {
        List<AlertRow> rows =
                jdbcTemplate.query(
                        SELECT_ALERT_BY_ID_FOR_UPDATE_SQL,
                        (rs, rowNum) -> mapAlertRow(rs),
                        alertId);
        return rows.stream().findFirst();
    }

    public void updateClaimed(String alertId, String claimedBy, Instant claimedAt) {
        jdbcTemplate.update(
                UPDATE_CLAIM_ALERT_SQL,
                claimedBy,
                OffsetDateTime.ofInstant(claimedAt, ZoneOffset.UTC),
                alertId);
    }

    public void updateReleased(String alertId) {
        jdbcTemplate.update(UPDATE_RELEASE_ALERT_SQL, alertId);
    }

    public void updateResolved(
            String alertId, String resolvedBy, Instant resolvedAt, String resolutionNote) {
        jdbcTemplate.update(
                UPDATE_RESOLVE_ALERT_SQL,
                resolvedBy,
                OffsetDateTime.ofInstant(resolvedAt, ZoneOffset.UTC),
                resolutionNote,
                alertId);
    }

    public void insertAuditAndOutbox(
            String alertId,
            Instant at,
            String actor,
            String action,
            String fromStatus,
            String toStatus) {
        OffsetDateTime utcTimestamp = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbcTemplate.update(
                INSERT_ALERT_AUDIT_SQL, alertId, utcTimestamp, actor, action, fromStatus, toStatus);
        jdbcTemplate.update(INSERT_ALERT_OUTBOX_SQL, alertId, action, utcTimestamp);
    }

    public boolean existsByAlertId(String alertId) {
        List<Integer> found =
                jdbcTemplate.query(EXISTS_ALERT_SQL, (rs, rowNum) -> rs.getInt(1), alertId);
        return !found.isEmpty();
    }

    public List<AlertAuditRow> findAuditByAlertId(String alertId) {
        return jdbcTemplate.query(
                SELECT_ALERT_AUDIT_SQL,
                (rs, rowNum) ->
                        new AlertAuditRow(
                                rs.getObject("at", OffsetDateTime.class).toInstant(),
                                rs.getString("actor"),
                                rs.getString("action"),
                                rs.getString("from_status"),
                                rs.getString("to_status")),
                alertId);
    }

    protected static AlertRow mapAlertRow(ResultSet rs) throws SQLException {
        return new AlertRow(
                rs.getString("alert_id"),
                rs.getString("asset_id"),
                rs.getString("zone_id"),
                rs.getString("status"),
                rs.getObject("opened_at", OffsetDateTime.class).toInstant(),
                rs.getString("trigger_report_id"),
                rs.getObject("trigger_observed_at", OffsetDateTime.class).toInstant(),
                rs.getString("claimed_by"),
                toInstantOrNull(rs.getObject("claimed_at", OffsetDateTime.class)),
                rs.getString("resolved_by"),
                toInstantOrNull(rs.getObject("resolved_at", OffsetDateTime.class)),
                rs.getString("resolution_note"));
    }

    private static Instant toInstantOrNull(OffsetDateTime odt) {
        return odt != null ? odt.toInstant() : null;
    }

    public record AlertRow(
            String alertId,
            String assetId,
            String zoneId,
            String status,
            Instant openedAt,
            String triggerReportId,
            Instant triggerObservedAt,
            String claimedBy,
            Instant claimedAt,
            String resolvedBy,
            Instant resolvedAt,
            String resolutionNote) {}

    public record AlertAuditRow(
            Instant at, String actor, String action, String fromStatus, String toStatus) {}
}
