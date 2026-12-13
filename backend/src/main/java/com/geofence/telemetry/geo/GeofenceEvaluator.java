package com.geofence.telemetry.geo;

import java.util.List;

public interface GeofenceEvaluator {

    List<MatchedZone> evaluate(double lat, double lon);

    default List<String> matchingZoneIds(double lat, double lon) {
        return evaluate(lat, lon).stream().map(MatchedZone::zoneId).toList();
    }

    default List<String> matchingRestrictedZoneIds(double lat, double lon) {
        return evaluate(lat, lon).stream()
                .filter(zone -> zone.zoneClass() == ZoneClass.RESTRICTED)
                .map(MatchedZone::zoneId)
                .toList();
    }

    List<ZoneDefinition> loadedZones();
}
