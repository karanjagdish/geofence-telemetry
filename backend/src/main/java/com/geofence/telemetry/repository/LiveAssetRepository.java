package com.geofence.telemetry.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class LiveAssetRepository {

    private static final String BASE_COLUMNS =
            """
            SELECT asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, source_type, zone_ids, updated_at
            FROM asset_current
            """;

    private static final String SNAPSHOT_NORMAL_BBOX_SQL =
            BASE_COLUMNS
                    + """
                    WHERE lat >= ? AND lat <= ? AND lon >= ? AND lon <= ?
                    ORDER BY asset_id ASC
                    LIMIT ?
                    """;

    private static final String SNAPSHOT_ANTIMERIDIAN_BBOX_SQL =
            BASE_COLUMNS
                    + """
                    WHERE lat >= ? AND lat <= ? AND (lon >= ? OR lon <= ?)
                    ORDER BY asset_id ASC
                    LIMIT ?
                    """;

    private static final String DELTA_NORMAL_BBOX_SQL =
            BASE_COLUMNS
                    + """
                    WHERE lat >= ? AND lat <= ? AND lon >= ? AND lon <= ? AND updated_at > ?::timestamptz
                    ORDER BY asset_id ASC
                    LIMIT ?
                    """;

    private static final String DELTA_ANTIMERIDIAN_BBOX_SQL =
            BASE_COLUMNS
                    + """
                    WHERE lat >= ? AND lat <= ? AND (lon >= ? OR lon <= ?) AND updated_at > ?::timestamptz
                    ORDER BY asset_id ASC
                    LIMIT ?
                    """;

    private static final RowMapper<LiveAssetRow> ROW_MAPPER = LiveAssetRepository::mapRow;

    private final JdbcTemplate jdbcTemplate;

    public LiveAssetRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<LiveAssetRow> findInBbox(
            double minLon,
            double minLat,
            double maxLon,
            double maxLat,
            Instant since,
            int limitPlusOne) {
        boolean antimeridian = minLon > maxLon;
        if (since == null) {
            String sql = antimeridian ? SNAPSHOT_ANTIMERIDIAN_BBOX_SQL : SNAPSHOT_NORMAL_BBOX_SQL;
            return jdbcTemplate.query(
                    sql, ROW_MAPPER, minLat, maxLat, minLon, maxLon, limitPlusOne);
        }
        String sql = antimeridian ? DELTA_ANTIMERIDIAN_BBOX_SQL : DELTA_NORMAL_BBOX_SQL;
        return jdbcTemplate.query(
                sql, ROW_MAPPER, minLat, maxLat, minLon, maxLon, since.toString(), limitPlusOne);
    }

    private static LiveAssetRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new LiveAssetRow(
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

    public record LiveAssetRow(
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
}
