package com.geofence.telemetry.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AlertOutboxRepository {

    private static final String FIND_LATEST_SEQ_SQL =
            "SELECT COALESCE(MAX(seq), 0) FROM alert_outbox";

    private static final String FIND_OLDEST_SEQ_SQL = "SELECT MIN(seq) FROM alert_outbox";

    private static final String FIND_AFTER_SEQ_SQL =
            """
            SELECT seq, alert_id, event_type, created_at
            FROM alert_outbox
            WHERE seq > ?
            ORDER BY seq ASC
            LIMIT ?
            """;

    private static final String DELETE_OLDER_THAN_SQL =
            "DELETE FROM alert_outbox WHERE created_at < ?::timestamptz";

    private static final RowMapper<OutboxEventRow> ROW_MAPPER = AlertOutboxRepository::mapRow;

    private final JdbcTemplate jdbcTemplate;

    public AlertOutboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long findLatestSeq() {
        Long latest = jdbcTemplate.queryForObject(FIND_LATEST_SEQ_SQL, Long.class);
        return latest != null ? latest : 0L;
    }

    public Optional<Long> findOldestSeq() {
        Long oldest = jdbcTemplate.queryForObject(FIND_OLDEST_SEQ_SQL, Long.class);
        return Optional.ofNullable(oldest);
    }

    public List<OutboxEventRow> findAfterSeq(long lastSeq, int limit) {
        return jdbcTemplate.query(FIND_AFTER_SEQ_SQL, ROW_MAPPER, lastSeq, limit);
    }

    public int deleteOlderThan(Instant cutoff) {
        return jdbcTemplate.update(DELETE_OLDER_THAN_SQL, cutoff.toString());
    }

    private static OutboxEventRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new OutboxEventRow(
                rs.getLong("seq"),
                rs.getString("alert_id"),
                rs.getString("event_type"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    public record OutboxEventRow(long seq, String alertId, String eventType, Instant createdAt) {}
}
