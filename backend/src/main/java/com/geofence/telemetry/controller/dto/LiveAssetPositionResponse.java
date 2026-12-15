package com.geofence.telemetry.controller.dto;

import java.time.Instant;
import java.util.List;

public record LiveAssetPositionResponse(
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
        List<String> zoneIds,
        Instant updatedAt) {}
