package com.geofence.telemetry.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class IngestRepository {

    private static final int MAX_RAW_LINE_CHARS = 4096;
    private static final int MAX_DETAIL_CHARS = 512;

    // Lock in key order, not asset_id order: two asset ids can share a hashtext() key, and
    // string order would then let two batches take the same keys in opposite orders (deadlock).
    private static final String ACQUIRE_ASSET_LOCKS_SQL =
            """
            SELECT pg_advisory_xact_lock(h.lock_key)
            FROM (SELECT DISTINCT hashtext(t.asset_id) AS lock_key FROM unnest(?::text[]) AS t(asset_id)) h
            ORDER BY h.lock_key
            """;

    private static final String INSERT_REPORTS_SQL =
            """
            INSERT INTO reports (
                report_id, asset_id, kind, observed_at, lat, lon, speed_kn, heading_deg, source, source_type, received_at
            )
            SELECT
                t.report_id,
                t.asset_id,
                t.kind,
                t.observed_at::timestamptz,
                t.lat,
                t.lon,
                t.speed_kn,
                t.heading_deg,
                t.source,
                t.source_type,
                ?::timestamptz
            FROM unnest(
                ?::text[],
                ?::text[],
                ?::text[],
                ?::text[],
                ?::float8[],
                ?::float8[],
                ?::float8[],
                ?::float8[],
                ?::text[],
                ?::text[]
            ) AS t(report_id, asset_id, kind, observed_at, lat, lon, speed_kn, heading_deg, source, source_type)
            ON CONFLICT (report_id) DO NOTHING
            RETURNING report_id
            """;

    private static final String SELECT_CURRENT_ASSETS_SQL =
            """
            SELECT asset_id, report_id, observed_at, zone_ids
            FROM asset_current
            WHERE asset_id = ANY(?::text[])
            """;

    private static final String UPSERT_ASSET_CURRENT_SQL =
            """
            INSERT INTO asset_current (
                asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, source_type, zone_ids, updated_at
            )
            SELECT
                t.asset_id,
                t.report_id,
                t.observed_at::timestamptz,
                t.lat,
                t.lon,
                t.kind,
                t.speed_kn,
                t.heading_deg,
                t.source,
                t.source_type,
                t.zone_ids,
                ?::timestamptz
            FROM unnest(
                ?::text[],
                ?::text[],
                ?::text[],
                ?::float8[],
                ?::float8[],
                ?::text[],
                ?::float8[],
                ?::float8[],
                ?::text[],
                ?::text[],
                ?::text[]
            ) AS t(asset_id, report_id, observed_at, lat, lon, kind, speed_kn, heading_deg, source, source_type, zone_ids)
            ON CONFLICT (asset_id) DO UPDATE SET
                report_id = EXCLUDED.report_id,
                observed_at = EXCLUDED.observed_at,
                lat = EXCLUDED.lat,
                lon = EXCLUDED.lon,
                kind = EXCLUDED.kind,
                speed_kn = EXCLUDED.speed_kn,
                heading_deg = EXCLUDED.heading_deg,
                source = EXCLUDED.source,
                source_type = EXCLUDED.source_type,
                zone_ids = EXCLUDED.zone_ids,
                updated_at = EXCLUDED.updated_at
            WHERE (EXCLUDED.observed_at, EXCLUDED.report_id) > (asset_current.observed_at, asset_current.report_id)
            """;

    private static final String INSERT_ALERTS_SQL =
            """
            INSERT INTO alerts (
                alert_id, asset_id, zone_id, status, opened_at, trigger_report_id, trigger_observed_at
            )
            SELECT
                t.alert_id,
                t.asset_id,
                t.zone_id,
                'OPEN',
                t.opened_at::timestamptz,
                t.trigger_report_id,
                t.trigger_observed_at::timestamptz
            FROM unnest(
                ?::text[],
                ?::text[],
                ?::text[],
                ?::text[],
                ?::text[],
                ?::text[]
            ) AS t(alert_id, asset_id, zone_id, opened_at, trigger_report_id, trigger_observed_at)
            ON CONFLICT (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED') DO NOTHING
            RETURNING alert_id
            """;

    private static final String INSERT_ALERT_AUDIT_OPENED_SQL =
            """
            INSERT INTO alert_audit (alert_id, at, actor, action, from_status, to_status)
            SELECT
                t.alert_id,
                t.at::timestamptz,
                'system',
                'OPENED',
                NULL,
                'OPEN'
            FROM unnest(?::text[], ?::text[]) AS t(alert_id, at)
            """;

    private static final String INSERT_ALERT_OUTBOX_OPENED_SQL =
            """
            INSERT INTO alert_outbox (alert_id, event_type, created_at)
            SELECT
                t.alert_id,
                'OPENED',
                t.created_at::timestamptz
            FROM unnest(?::text[], ?::text[]) AS t(alert_id, created_at)
            """;

    private static final String INSERT_REJECTED_REPORTS_SQL =
            """
            INSERT INTO rejected_reports (received_at, code, detail, raw_line)
            SELECT
                ?::timestamptz,
                t.code,
                t.detail,
                t.raw_line
            FROM unnest(?::text[], ?::text[], ?::text[]) AS t(code, detail, raw_line)
            """;

    private static final String INCREMENT_STATS_BUCKET_SQL =
            """
            UPDATE ingest_stats_buckets
            SET received = received + ?,
                accepted = accepted + ?,
                duplicates = duplicates + ?,
                rejected = rejected + ?
            WHERE bucket_id = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public IngestRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void acquireAssetLocks(List<String> sortedDistinctAssetIds) {
        if (sortedDistinctAssetIds.isEmpty()) {
            return;
        }
        String[] assetIds = sortedDistinctAssetIds.toArray(String[]::new);
        jdbcTemplate.query(
                ACQUIRE_ASSET_LOCKS_SQL,
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("text", assetIds)),
                rs -> {
                    while (rs.next()) {
                        // Drain all rows to guarantee every lock call is executed in order.
                    }
                    return null;
                });
    }

    public Set<String> insertReportsIdempotently(List<ReportRow> rows, Instant receivedAt) {
        if (rows.isEmpty()) {
            return Set.of();
        }
        int size = rows.size();
        String[] reportIds = new String[size];
        String[] assetIds = new String[size];
        String[] kinds = new String[size];
        String[] observedAts = new String[size];
        Double[] lats = new Double[size];
        Double[] lons = new Double[size];
        Double[] speedKns = new Double[size];
        Double[] headingDegs = new Double[size];
        String[] sources = new String[size];
        String[] sourceTypes = new String[size];

        for (int i = 0; i < size; i++) {
            ReportRow row = rows.get(i);
            reportIds[i] = row.reportId();
            assetIds[i] = row.assetId();
            kinds[i] = row.kind();
            observedAts[i] = row.observedAt().toString();
            lats[i] = row.lat();
            lons[i] = row.lon();
            speedKns[i] = row.speedKn();
            headingDegs[i] = row.headingDeg();
            sources[i] = row.source();
            sourceTypes[i] = row.sourceType();
        }

        List<String> inserted =
                jdbcTemplate.query(
                        INSERT_REPORTS_SQL,
                        ps -> {
                            var conn = ps.getConnection();
                            ps.setString(1, receivedAt.toString());
                            ps.setArray(2, conn.createArrayOf("text", reportIds));
                            ps.setArray(3, conn.createArrayOf("text", assetIds));
                            ps.setArray(4, conn.createArrayOf("text", kinds));
                            ps.setArray(5, conn.createArrayOf("text", observedAts));
                            ps.setArray(6, conn.createArrayOf("float8", lats));
                            ps.setArray(7, conn.createArrayOf("float8", lons));
                            ps.setArray(8, conn.createArrayOf("float8", speedKns));
                            ps.setArray(9, conn.createArrayOf("float8", headingDegs));
                            ps.setArray(10, conn.createArrayOf("text", sources));
                            ps.setArray(11, conn.createArrayOf("text", sourceTypes));
                        },
                        (rs, rowNum) -> rs.getString("report_id"));
        return new HashSet<>(inserted);
    }

    public Map<String, AssetCurrentRecord> findCurrentStatesByAssetIds(List<String> assetIds) {
        if (assetIds.isEmpty()) {
            return Map.of();
        }
        String[] ids = assetIds.toArray(String[]::new);
        Map<String, AssetCurrentRecord> states = new HashMap<>(assetIds.size());
        jdbcTemplate.query(
                SELECT_CURRENT_ASSETS_SQL,
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("text", ids)),
                rs -> {
                    String assetId = rs.getString("asset_id");
                    String reportId = rs.getString("report_id");
                    Instant observedAt =
                            rs.getObject("observed_at", OffsetDateTime.class).toInstant();
                    String zoneIdsJson = rs.getString("zone_ids");
                    states.put(
                            assetId,
                            new AssetCurrentRecord(assetId, reportId, observedAt, zoneIdsJson));
                });
        return states;
    }

    public void upsertAssetCurrent(List<AssetCurrentUpsertRow> rows, Instant updatedAt) {
        if (rows.isEmpty()) {
            return;
        }
        int size = rows.size();
        String[] assetIds = new String[size];
        String[] reportIds = new String[size];
        String[] observedAts = new String[size];
        Double[] lats = new Double[size];
        Double[] lons = new Double[size];
        String[] kinds = new String[size];
        Double[] speedKns = new Double[size];
        Double[] headingDegs = new Double[size];
        String[] sources = new String[size];
        String[] sourceTypes = new String[size];
        String[] zoneIds = new String[size];

        for (int i = 0; i < size; i++) {
            AssetCurrentUpsertRow row = rows.get(i);
            assetIds[i] = row.assetId();
            reportIds[i] = row.reportId();
            observedAts[i] = row.observedAt().toString();
            lats[i] = row.lat();
            lons[i] = row.lon();
            kinds[i] = row.kind();
            speedKns[i] = row.speedKn();
            headingDegs[i] = row.headingDeg();
            sources[i] = row.source();
            sourceTypes[i] = row.sourceType();
            zoneIds[i] = row.zoneIdsJson();
        }

        jdbcTemplate.update(
                UPSERT_ASSET_CURRENT_SQL,
                ps -> {
                    var conn = ps.getConnection();
                    ps.setString(1, updatedAt.toString());
                    ps.setArray(2, conn.createArrayOf("text", assetIds));
                    ps.setArray(3, conn.createArrayOf("text", reportIds));
                    ps.setArray(4, conn.createArrayOf("text", observedAts));
                    ps.setArray(5, conn.createArrayOf("float8", lats));
                    ps.setArray(6, conn.createArrayOf("float8", lons));
                    ps.setArray(7, conn.createArrayOf("text", kinds));
                    ps.setArray(8, conn.createArrayOf("float8", speedKns));
                    ps.setArray(9, conn.createArrayOf("float8", headingDegs));
                    ps.setArray(10, conn.createArrayOf("text", sources));
                    ps.setArray(11, conn.createArrayOf("text", sourceTypes));
                    ps.setArray(12, conn.createArrayOf("text", zoneIds));
                });
    }

    public Set<String> insertAlertsIdempotently(List<AlertInsertRow> rows) {
        if (rows.isEmpty()) {
            return Set.of();
        }
        int size = rows.size();
        String[] alertIds = new String[size];
        String[] assetIds = new String[size];
        String[] zoneIds = new String[size];
        String[] openedAts = new String[size];
        String[] triggerReportIds = new String[size];
        String[] triggerObservedAts = new String[size];

        for (int i = 0; i < size; i++) {
            AlertInsertRow row = rows.get(i);
            alertIds[i] = row.alertId();
            assetIds[i] = row.assetId();
            zoneIds[i] = row.zoneId();
            openedAts[i] = row.openedAt().toString();
            triggerReportIds[i] = row.triggerReportId();
            triggerObservedAts[i] = row.triggerObservedAt().toString();
        }

        List<String> inserted =
                jdbcTemplate.query(
                        INSERT_ALERTS_SQL,
                        ps -> {
                            var conn = ps.getConnection();
                            ps.setArray(1, conn.createArrayOf("text", alertIds));
                            ps.setArray(2, conn.createArrayOf("text", assetIds));
                            ps.setArray(3, conn.createArrayOf("text", zoneIds));
                            ps.setArray(4, conn.createArrayOf("text", openedAts));
                            ps.setArray(5, conn.createArrayOf("text", triggerReportIds));
                            ps.setArray(6, conn.createArrayOf("text", triggerObservedAts));
                        },
                        (rs, rowNum) -> rs.getString("alert_id"));
        return new HashSet<>(inserted);
    }

    public void insertOpenedAuditAndOutbox(List<AlertOpenedEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        int size = events.size();
        String[] alertIds = new String[size];
        String[] timestamps = new String[size];
        for (int i = 0; i < size; i++) {
            AlertOpenedEvent event = events.get(i);
            alertIds[i] = event.alertId();
            timestamps[i] = event.at().toString();
        }

        jdbcTemplate.update(
                INSERT_ALERT_AUDIT_OPENED_SQL,
                ps -> {
                    var conn = ps.getConnection();
                    ps.setArray(1, conn.createArrayOf("text", alertIds));
                    ps.setArray(2, conn.createArrayOf("text", timestamps));
                });

        jdbcTemplate.update(
                INSERT_ALERT_OUTBOX_OPENED_SQL,
                ps -> {
                    var conn = ps.getConnection();
                    ps.setArray(1, conn.createArrayOf("text", alertIds));
                    ps.setArray(2, conn.createArrayOf("text", timestamps));
                });
    }

    public void insertRejectedReports(List<RejectedReportRow> rows, Instant receivedAt) {
        if (rows.isEmpty()) {
            return;
        }
        int size = rows.size();
        String[] codes = new String[size];
        String[] details = new String[size];
        String[] rawLines = new String[size];

        for (int i = 0; i < size; i++) {
            RejectedReportRow row = rows.get(i);
            codes[i] = row.code();
            details[i] = sanitizeAndTruncate(row.detail(), MAX_DETAIL_CHARS);
            rawLines[i] = sanitizeAndTruncate(row.rawLine(), MAX_RAW_LINE_CHARS);
        }

        jdbcTemplate.update(
                INSERT_REJECTED_REPORTS_SQL,
                ps -> {
                    var conn = ps.getConnection();
                    ps.setString(1, receivedAt.toString());
                    ps.setArray(2, conn.createArrayOf("text", codes));
                    ps.setArray(3, conn.createArrayOf("text", details));
                    ps.setArray(4, conn.createArrayOf("text", rawLines));
                });
    }

    public void incrementStatsBucket(
            int bucketId, long received, long accepted, long duplicates, long rejected) {
        jdbcTemplate.update(
                INCREMENT_STATS_BUCKET_SQL, received, accepted, duplicates, rejected, bucketId);
    }

    private static String sanitizeAndTruncate(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        String sanitized = value.replace('\0', '\uFFFD');
        return sanitized.length() <= maxChars ? sanitized : sanitized.substring(0, maxChars);
    }

    public record ReportRow(
            String reportId,
            String assetId,
            String kind,
            Instant observedAt,
            double lat,
            double lon,
            Double speedKn,
            Double headingDeg,
            String source,
            String sourceType) {}

    public record AssetCurrentRecord(
            String assetId, String reportId, Instant observedAt, String zoneIdsJson) {}

    public record AssetCurrentUpsertRow(
            String assetId,
            String reportId,
            Instant observedAt,
            double lat,
            double lon,
            String kind,
            Double speedKn,
            Double headingDeg,
            String source,
            String sourceType,
            String zoneIdsJson) {}

    public record AlertInsertRow(
            String alertId,
            String assetId,
            String zoneId,
            Instant openedAt,
            String triggerReportId,
            Instant triggerObservedAt) {}

    public record AlertOpenedEvent(String alertId, Instant at) {}

    public record RejectedReportRow(String code, String detail, String rawLine) {}
}
