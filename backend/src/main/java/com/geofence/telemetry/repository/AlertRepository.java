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

    private static final String EXISTS_ALERT_SQL =
            """
            SELECT 1
            FROM alerts
            WHERE alert_id = ?
            """;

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
