package com.geofence.telemetry.geo;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.algorithm.Orientation;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.springframework.core.io.DefaultResourceLoader;

class ZoneGeoJsonLoaderTest {

    private final ZoneGeoJsonLoader loader =
            ZoneGeoJsonLoader.defaultLoader(new ObjectMapper(), new DefaultResourceLoader());

    @Test
    void loadsAndNormalizesAllTwelveZonesWithValidJtsGeometries() {
        List<ZoneDefinition> zones = loader.loadZones();

        assertThat(zones).hasSize(12);
        assertThat(zones.stream().map(ZoneDefinition::zoneId).toList())
                .containsExactly(
                        "Z-01", "Z-02", "Z-03", "Z-04", "Z-05", "Z-06", "Z-07", "Z-08", "Z-09",
                        "Z-10", "Z-11", "Z-12");

        for (ZoneDefinition zone : zones) {
            assertThat(zone.geometry().isValid())
                    .as("Zone %s JTS geometry should be valid", zone.zoneId())
                    .isTrue();
            assertThat(zone.geometryJson().isObject()).isTrue();
            assertThat(zone.geometryJson().path("type").asText()).isIn("Polygon", "MultiPolygon");
        }
    }

    @Test
    void normalizesZ02ClockwiseExteriorToCounterClockwiseAndPreservesZ03Hole() {
        Map<String, ZoneDefinition> byId =
                loader.loadZones().stream()
                        .collect(Collectors.toMap(ZoneDefinition::zoneId, Function.identity()));

        ZoneDefinition z02 = byId.get("Z-02");
        assertThat(z02.geometry()).isInstanceOf(Polygon.class);
        Polygon z02Poly = (Polygon) z02.geometry();
        assertThat(Orientation.isCCW(z02Poly.getExteriorRing().getCoordinateSequence())).isTrue();

        JsonNode z02Exterior = z02.geometryJson().path("coordinates").get(0);
        assertThat(isRingCcw(z02Exterior)).isTrue();

        ZoneDefinition z03 = byId.get("Z-03");
        assertThat(z03.geometry()).isInstanceOf(Polygon.class);
        Polygon z03Poly = (Polygon) z03.geometry();
        assertThat(z03Poly.getNumInteriorRing()).isEqualTo(1);
        assertThat(Orientation.isCCW(z03Poly.getExteriorRing().getCoordinateSequence())).isTrue();
        assertThat(Orientation.isCCW(z03Poly.getInteriorRingN(0).getCoordinateSequence()))
                .isFalse();
    }

    @Test
    void splitsZ08AntimeridianCrossingIntoValidWestAndEastMultiPolygon() {
        Map<String, ZoneDefinition> byId =
                loader.loadZones().stream()
                        .collect(Collectors.toMap(ZoneDefinition::zoneId, Function.identity()));

        ZoneDefinition z08 = byId.get("Z-08");
        assertThat(z08.geometry()).isInstanceOf(MultiPolygon.class);
        MultiPolygon mp = (MultiPolygon) z08.geometry();
        assertThat(mp.getNumGeometries()).isEqualTo(2);
        assertThat(mp.isValid()).isTrue();

        assertThat(z08.geometryJson().path("type").asText()).isEqualTo("MultiPolygon");
        JsonNode polygons = z08.geometryJson().path("coordinates");
        assertThat(polygons).hasSize(2);

        for (JsonNode polygon : polygons) {
            JsonNode outerRing = polygon.get(0);
            assertThat(isRingCcw(outerRing)).isTrue();
            for (int i = 0; i < outerRing.size() - 1; i++) {
                double lon1 = outerRing.get(i).get(0).asDouble();
                double lon2 = outerRing.get(i + 1).get(0).asDouble();
                assertThat(lon1).isBetween(-180.0, 180.0);
                assertThat(lon2).isBetween(-180.0, 180.0);
                assertThat(Math.abs(lon2 - lon1)).isLessThanOrEqualTo(180.0);
            }
        }
    }

    @Test
    void preservesZoneClassificationsAndMultiPolygonParts() {
        Map<String, ZoneDefinition> byId =
                loader.loadZones().stream()
                        .collect(Collectors.toMap(ZoneDefinition::zoneId, Function.identity()));

        assertThat(byId.get("Z-06").geometry()).isInstanceOf(MultiPolygon.class);
        assertThat(((MultiPolygon) byId.get("Z-06").geometry()).getNumGeometries()).isEqualTo(2);

        assertThat(byId.get("Z-09").zoneClass()).isEqualTo(ZoneClass.ADVISORY);
        assertThat(byId.get("Z-10").zoneClass()).isEqualTo(ZoneClass.ADVISORY);
        assertThat(byId.get("Z-01").zoneClass()).isEqualTo(ZoneClass.RESTRICTED);
        assertThat(byId.get("Z-08").zoneClass()).isEqualTo(ZoneClass.RESTRICTED);
    }

    private static boolean isRingCcw(JsonNode ringNode) {
        List<Coordinate> coords = new ArrayList<>(ringNode.size());
        for (JsonNode pt : ringNode) {
            coords.add(new Coordinate(pt.get(0).asDouble(), pt.get(1).asDouble()));
        }
        return Orientation.isCCW(coords.toArray(Coordinate[]::new));
    }
}
