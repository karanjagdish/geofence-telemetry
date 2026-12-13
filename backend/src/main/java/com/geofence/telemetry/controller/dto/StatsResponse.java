package com.geofence.telemetry.controller.dto;

public record StatsResponse(
        long received,
        long accepted,
        long duplicates,
        long rejected,
        long assets,
        AlertCounts alerts) {

    public record AlertCounts(long open, long claimed, long resolved) {}
}
