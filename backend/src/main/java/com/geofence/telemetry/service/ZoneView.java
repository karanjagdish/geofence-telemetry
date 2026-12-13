package com.geofence.telemetry.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.geofence.telemetry.geo.ZoneClass;

public record ZoneView(String zoneId, String name, ZoneClass zoneClass, JsonNode geometry) {}
