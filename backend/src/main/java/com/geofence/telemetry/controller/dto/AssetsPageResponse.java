package com.geofence.telemetry.controller.dto;

import java.util.List;

public record AssetsPageResponse(List<AssetPositionResponse> items, boolean truncated) {}
