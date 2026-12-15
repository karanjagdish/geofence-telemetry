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
public class AssetRepository {

    private static final String SELECT_ASSETS_NORMAL_BBOX_SQL =
            """
            SELECT
                asset_id,
                kind,
                report_id,
                observed_at,
                lat,
                lon,
                speed_kn,
                heading_deg,
                source,
                source_type,
                zone_ids,
                updated_at
            FROM asset_current
            WHERE lat BETWEEN ? AND ?
              AND lon >= ?
              AND lon <= ?
            ORDER BY asset_id ASC
            LIMIT ?
            """;

    private static final String SELECT_ASSETS_ANTIMERIDIAN_BBOX_SQL =
            """
            SELECT
                asset_id,
                kind,
                report_id,
                observed_at,
                lat,
                lon,
                speed_kn,
                heading_deg,
                source,
                source_type,
                zone_ids,
                updated_at
            FROM asset_current
            WHERE lat BETWEEN ? AND ?
              AND (lon >= ? OR lon <= ?)
            ORDER BY asset_id ASC
            LIMIT ?
            """;

    private static final String SELECT_ASSET_BY_ID_SQL =
            """
            SELECT
                asset_id,
                kind,
                report_id,
                observed_at,
                lat,
                lon,
                speed_kn,
                heading_deg,
                source,
                source_type,
                zone_ids,
                updated_at
            FROM asset_current
            WHERE asset_id = ?
            """;

    private static final String EXISTS_ASSET_SQL =
            """
            SELECT 1
            FROM asset_current
            WHERE asset_id = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public AssetRepository(
            JdbcTemplate jdbcTemplate, NamedParameterJdbcTemplate namedJdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = namedJdbcTemplate;
    }

    public List<AssetCurrentRow> findAssetsInBbox(
            double minLon, double minLat, double maxLon, double maxLat, int limitPlusOne) {
        boolean crossesAntimeridian = minLon > maxLon;
        String sql =
                crossesAntimeridian
                        ? SELECT_ASSETS_ANTIMERIDIAN_BBOX_SQL
                        : SELECT_ASSETS_NORMAL_BBOX_SQL;
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> mapAssetCurrentRow(rs),
                minLat,
                maxLat,
                minLon,
                maxLon,
                limitPlusOne);
    }

    public Optional<AssetCurrentRow> findByAssetId(String assetId) {
        List<AssetCurrentRow> rows =
                jdbcTemplate.query(
                        SELECT_ASSET_BY_ID_SQL, (rs, rowNum) -> mapAssetCurrentRow(rs), assetId);
        return rows.stream().findFirst();
    }

    public boolean existsByAssetId(String assetId) {
        List<Integer> found =
                jdbcTemplate.query(EXISTS_ASSET_SQL, (rs, rowNum) -> rs.getInt(1), assetId);
        return !found.isEmpty();
    }

    public List<AssetTrackRow> findTrack(
            String assetId, Instant from, Instant to, String sourceType, int limitPlusOne) {
        StringBuilder sql =
                new StringBuilder(
                        """
                        SELECT
                            report_id,
                            observed_at,
                            lat,
                            lon,
                            source,
                            source_type
                        FROM reports
                        WHERE asset_id = :assetId
                        """);
        MapSqlParameterSource params = new MapSqlParameterSource("assetId", assetId);
        if (from != null) {
            sql.append(" AND observed_at >= :from");
            params.addValue("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
        }
        if (to != null) {
            sql.append(" AND observed_at <= :to");
            params.addValue("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        }
        if (sourceType != null) {
            appendSourceTypeFilter(sql, sourceType);
            params.addValue("sourceType", sourceType);
        }
        sql.append(" ORDER BY observed_at ASC, report_id ASC LIMIT :limitPlusOne");
        params.addValue("limitPlusOne", limitPlusOne);

        return namedJdbcTemplate.query(
                sql.toString(),
                params,
                (rs, rowNum) ->
                        new AssetTrackRow(
                                rs.getString("report_id"),
                                rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                                rs.getDouble("lat"),
                                rs.getDouble("lon"),
                                rs.getString("source"),
                                rs.getString("source_type")));
    }

    private static void appendSourceTypeFilter(StringBuilder sql, String sourceType) {
        switch (sourceType) {
            case "SATELLITE" ->
                    sql.append(
                            " AND (source_type = :sourceType OR (source_type IS NULL AND starts_with(source, 'SAT')))");
            case "GROUND" ->
                    sql.append(
                            " AND (source_type = :sourceType OR (source_type IS NULL AND starts_with(source, 'GND')))");
            case "MOBILE" ->
                    sql.append(
                            " AND (source_type = :sourceType OR (source_type IS NULL AND starts_with(source, 'MOB')))");
            case "UNKNOWN" ->
                    sql.append(
                            " AND (source_type = :sourceType OR (source_type IS NULL AND (source IS NULL OR (NOT starts_with(source, 'SAT') AND NOT starts_with(source, 'GND') AND NOT starts_with(source, 'MOB')))))");
            default -> sql.append(" AND source_type = :sourceType");
        }
    }

    private static AssetCurrentRow mapAssetCurrentRow(ResultSet rs) throws SQLException {
        return new AssetCurrentRow(
                rs.getString("asset_id"),
                rs.getString("kind"),
                rs.getString("report_id"),
                rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                rs.getDouble("lat"),
                rs.getDouble("lon"),
                rs.getObject("speed_kn", Double.class),
                rs.getObject("heading_deg", Double.class),
                rs.getString("source"),
                rs.getString("source_type"),
                rs.getString("zone_ids"),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    public record AssetCurrentRow(
            String assetId,
            String kind,
            String reportId,
            Instant observedAt,
            double lat,
            double lon,
            Double speedKn,
            Double headingDeg,
            String source,
            String sourceType,
            String zoneIdsJson,
            Instant updatedAt) {}

    public record AssetTrackRow(
            String reportId,
            Instant observedAt,
            double lat,
            double lon,
            String source,
            String sourceType) {}
}
