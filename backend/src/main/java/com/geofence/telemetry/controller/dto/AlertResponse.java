package com.geofence.telemetry.controller.dto;

import java.time.Instant;

public record AlertResponse(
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
