package com.geofence.telemetry.geo;

import com.fasterxml.jackson.databind.JsonNode;
import org.locationtech.jts.geom.Geometry;

public record ZoneDefinition(
        String zoneId,
        String name,
        ZoneClass zoneClass,
        JsonNode geometryJson,
        Geometry geometry) {}
