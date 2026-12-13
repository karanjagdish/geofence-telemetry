package com.geofence.telemetry.controller.dto;

import java.util.List;

public record AssetTrackResponse(List<AssetTrackPointResponse> items, boolean truncated) {}
