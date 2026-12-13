package com.geofence.telemetry.controller.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.geofence.telemetry.geo.ZoneClass;

public record ZoneItemResponse(
        String zoneId, String name, ZoneClass zoneClass, JsonNode geometry) {}
