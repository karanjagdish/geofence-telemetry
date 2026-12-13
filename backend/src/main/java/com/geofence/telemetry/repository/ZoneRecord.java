package com.geofence.telemetry.repository;

import com.geofence.telemetry.geo.ZoneClass;

public record ZoneRecord(String zoneId, String name, ZoneClass zoneClass, String geojson) {}
