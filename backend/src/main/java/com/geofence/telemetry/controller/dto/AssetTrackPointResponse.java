package com.geofence.telemetry.controller.dto;

import java.time.Instant;

public record AssetTrackPointResponse(
        String reportId,
        Instant observedAt,
        double lat,
        double lon,
        String source,
        String sourceType) {}
