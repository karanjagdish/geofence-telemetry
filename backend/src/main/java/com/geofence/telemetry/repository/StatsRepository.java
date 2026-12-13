package com.geofence.telemetry.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class StatsRepository {

    private static final String SELECT_STATS_SQL =
            """
            SELECT
                (SELECT COALESCE(SUM(received), 0)::bigint FROM ingest_stats_buckets) AS received,
                (SELECT COALESCE(SUM(accepted), 0)::bigint FROM ingest_stats_buckets) AS accepted,
                (SELECT COALESCE(SUM(duplicates), 0)::bigint FROM ingest_stats_buckets) AS duplicates,
                (SELECT COALESCE(SUM(rejected), 0)::bigint FROM ingest_stats_buckets) AS rejected,
                (SELECT COUNT(*)::bigint FROM asset_current) AS assets,
                (SELECT COUNT(*) FILTER (WHERE status = 'OPEN')::bigint FROM alerts) AS open_alerts,
                (SELECT COUNT(*) FILTER (WHERE status = 'CLAIMED')::bigint FROM alerts) AS claimed_alerts,
                (SELECT COUNT(*) FILTER (WHERE status = 'RESOLVED')::bigint FROM alerts) AS resolved_alerts
            """;

    private final JdbcTemplate jdbcTemplate;

    public StatsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public StatsSnapshot fetchStats() {
        return jdbcTemplate.queryForObject(
                SELECT_STATS_SQL,
                (rs, rowNum) ->
                        new StatsSnapshot(
                                rs.getLong("received"),
                                rs.getLong("accepted"),
                                rs.getLong("duplicates"),
                                rs.getLong("rejected"),
                                rs.getLong("assets"),
                                rs.getLong("open_alerts"),
                                rs.getLong("claimed_alerts"),
                                rs.getLong("resolved_alerts")));
    }

    public record StatsSnapshot(
            long received,
            long accepted,
            long duplicates,
            long rejected,
            long assets,
            long openAlerts,
            long claimedAlerts,
            long resolvedAlerts) {}
}
