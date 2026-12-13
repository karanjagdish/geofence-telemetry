package com.geofence.telemetry.controller.dto;

import java.util.List;

public record AlertsPageResponse(List<AlertResponse> items, String nextCursor) {}
