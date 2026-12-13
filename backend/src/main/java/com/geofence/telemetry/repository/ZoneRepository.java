package com.geofence.telemetry.repository;

import com.geofence.telemetry.geo.ZoneClass;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ZoneRepository {

    private static final String UPSERT_SQL =
            """
            INSERT INTO zones (zone_id, name, zone_class, geojson)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (zone_id) DO UPDATE
            SET name = EXCLUDED.name,
                zone_class = EXCLUDED.zone_class,
                geojson = EXCLUDED.geojson
            """;

    private static final String SELECT_ALL_SQL =
            """
            SELECT zone_id, name, zone_class, geojson
            FROM zones
            ORDER BY zone_id ASC
            """;

    private final JdbcTemplate jdbcTemplate;

    public ZoneRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void upsertAll(List<ZoneRecord> zones) {
        if (zones.isEmpty()) {
            return;
        }
        List<ZoneRecord> sorted =
                zones.stream().sorted(Comparator.comparing(ZoneRecord::zoneId)).toList();
        jdbcTemplate.batchUpdate(
                UPSERT_SQL,
                sorted,
                sorted.size(),
                (ps, zone) -> {
                    ps.setString(1, zone.zoneId());
                    ps.setString(2, zone.name());
                    ps.setString(3, zone.zoneClass().name());
                    ps.setString(4, zone.geojson());
                });
    }

    public List<ZoneRecord> findAllOrderByZoneId() {
        return jdbcTemplate.query(
                SELECT_ALL_SQL,
                (rs, rowNum) ->
                        new ZoneRecord(
                                rs.getString("zone_id"),
                                rs.getString("name"),
                                ZoneClass.valueOf(rs.getString("zone_class")),
                                rs.getString("geojson")));
    }
}
