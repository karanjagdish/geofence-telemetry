package com.geofence.telemetry.controller.dto;

import java.time.Instant;
import java.util.List;

public record LiveAssetsResponse(
        Instant serverTime,
        Instant cursor,
        boolean snapshot,
        List<LiveAssetPositionResponse> items,
        boolean truncated) {}
