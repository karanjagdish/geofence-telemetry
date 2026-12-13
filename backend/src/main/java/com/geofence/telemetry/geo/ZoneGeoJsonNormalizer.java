package com.geofence.telemetry.geo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.locationtech.jts.algorithm.Orientation;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;

public final class ZoneGeoJsonNormalizer {

    private static final int WGS84_SRID = 4326;
    private static final BigDecimal THREE_SIXTY = BigDecimal.valueOf(360);

    private final GeometryFactory geometryFactory;
    private final ObjectMapper objectMapper;
    private final Polygon westClipBox;
    private final Polygon eastClipBox;

    public ZoneGeoJsonNormalizer(ObjectMapper objectMapper) {
        this.geometryFactory = new GeometryFactory(new PrecisionModel(), WGS84_SRID);
        this.objectMapper = objectMapper;
        this.westClipBox = createBox(0.0, 180.0, -90.0, 90.0);
        this.eastClipBox = createBox(180.0, 360.0, -90.0, 90.0);
    }

    public NormalizedGeometry normalize(String zoneId, JsonNode geometryNode) {
        if (geometryNode == null || !geometryNode.isObject()) {
            throw new IllegalStateException("Zone " + zoneId + " is missing a geometry object");
        }
        String type = geometryNode.path("type").asText("");
        JsonNode coordinates = geometryNode.get("coordinates");
        if (coordinates == null || !coordinates.isArray()) {
            throw new IllegalStateException(
                    "Zone " + zoneId + " is missing geometry coordinates array");
        }

        List<Polygon> normalizedPolygons = new ArrayList<>();
        switch (type) {
            case "Polygon" -> normalizedPolygons.addAll(normalizePolygonNode(zoneId, coordinates));
            case "MultiPolygon" -> {
                for (JsonNode polyNode : coordinates) {
                    normalizedPolygons.addAll(normalizePolygonNode(zoneId, polyNode));
                }
            }
            default ->
                    throw new IllegalStateException(
                            "Unsupported GeoJSON geometry type '" + type + "' for zone " + zoneId);
        }

        if (normalizedPolygons.isEmpty()) {
            throw new IllegalStateException("Zone " + zoneId + " produced no valid polygons");
        }

        Geometry resultGeometry =
                ("MultiPolygon".equals(type) || normalizedPolygons.size() > 1)
                        ? geometryFactory.createMultiPolygon(
                                normalizedPolygons.toArray(Polygon[]::new))
                        : normalizedPolygons.getFirst();

        if (!resultGeometry.isValid()) {
            throw new IllegalStateException(
                    "Normalized geometry for zone " + zoneId + " failed JTS isValid()");
        }

        JsonNode normalizedGeoJson = toGeoJsonNode(resultGeometry);
        return new NormalizedGeometry(resultGeometry, normalizedGeoJson);
    }

    public GeometryFactory geometryFactory() {
        return geometryFactory;
    }

    private List<Polygon> normalizePolygonNode(String zoneId, JsonNode ringsNode) {
        if (!ringsNode.isArray() || ringsNode.isEmpty()) {
            throw new IllegalStateException("Zone " + zoneId + " has empty polygon rings");
        }

        List<Coordinate[]> rings = new ArrayList<>(ringsNode.size());
        for (JsonNode ringNode : ringsNode) {
            rings.add(parseRing(zoneId, ringNode));
        }

        if (!crossesAntimeridian(rings)) {
            Polygon poly = buildPolygon(rings);
            Polygon oriented = enforceRfc7946Orientation(poly);
            if (!oriented.isValid()) {
                throw new IllegalStateException(
                        "Zone " + zoneId + " failed JTS isValid() after ring orientation");
            }
            return List.of(oriented);
        }

        List<Coordinate[]> unwrappedRings = new ArrayList<>(rings.size());
        for (Coordinate[] ring : rings) {
            Coordinate[] unwrapped = new Coordinate[ring.length];
            for (int i = 0; i < ring.length; i++) {
                double lon360 = unwrapLonTo360(ring[i].x);
                unwrapped[i] = new Coordinate(lon360, ring[i].y);
            }
            unwrappedRings.add(unwrapped);
        }

        Polygon unwrappedPoly = enforceRfc7946Orientation(buildPolygon(unwrappedRings));
        if (!unwrappedPoly.isValid()) {
            throw new IllegalStateException(
                    "Unwrapped antimeridian polygon for zone " + zoneId + " is not valid");
        }

        List<Polygon> splitPolygons = new ArrayList<>();
        collectPolygons(unwrappedPoly.intersection(westClipBox), false, splitPolygons);
        collectPolygons(unwrappedPoly.intersection(eastClipBox), true, splitPolygons);

        if (splitPolygons.isEmpty()) {
            throw new IllegalStateException(
                    "Splitting antimeridian polygon for zone " + zoneId + " produced empty result");
        }
        return splitPolygons;
    }

    private void collectPolygons(
            Geometry intersection, boolean shiftEastToNegative, List<Polygon> target) {
        for (int i = 0; i < intersection.getNumGeometries(); i++) {
            Geometry part = intersection.getGeometryN(i);
            if (part instanceof Polygon poly && poly.getArea() > 0.0) {
                Polygon shifted = shiftEastToNegative ? shiftEastToSignedLon(poly) : poly;
                Polygon oriented = enforceRfc7946Orientation(shifted);
                if (!oriented.isValid()) {
                    throw new IllegalStateException(
                            "Split polygon failed JTS isValid() after normalization");
                }
                target.add(oriented);
            }
        }
    }

    private Polygon shiftEastToSignedLon(Polygon poly) {
        LinearRing shell = shiftRing(poly.getExteriorRing());
        LinearRing[] holes = new LinearRing[poly.getNumInteriorRing()];
        for (int i = 0; i < poly.getNumInteriorRing(); i++) {
            holes[i] = shiftRing(poly.getInteriorRingN(i));
        }
        return geometryFactory.createPolygon(shell, holes);
    }

    private LinearRing shiftRing(org.locationtech.jts.geom.LineString ring) {
        Coordinate[] src = ring.getCoordinates();
        Coordinate[] shifted = new Coordinate[src.length];
        for (int i = 0; i < src.length; i++) {
            double lon = BigDecimal.valueOf(src[i].x).subtract(THREE_SIXTY).doubleValue();
            shifted[i] = new Coordinate(cleanZero(lon), cleanZero(src[i].y));
        }
        return geometryFactory.createLinearRing(shifted);
    }

    private Polygon enforceRfc7946Orientation(Polygon polygon) {
        LinearRing shell = ensureRingOrientation(polygon.getExteriorRing(), true);
        LinearRing[] holes = new LinearRing[polygon.getNumInteriorRing()];
        for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
            holes[i] = ensureRingOrientation(polygon.getInteriorRingN(i), false);
        }
        return geometryFactory.createPolygon(shell, holes);
    }

    private LinearRing ensureRingOrientation(
            org.locationtech.jts.geom.LineString ring, boolean expectCcw) {
        boolean isCcw = Orientation.isCCW(ring.getCoordinateSequence());
        if (isCcw == expectCcw) {
            return ring instanceof LinearRing lr
                    ? lr
                    : geometryFactory.createLinearRing(ring.getCoordinates());
        }
        Coordinate[] reversed = ring.reverse().getCoordinates();
        return geometryFactory.createLinearRing(reversed);
    }

    private Polygon buildPolygon(List<Coordinate[]> rings) {
        LinearRing shell = geometryFactory.createLinearRing(rings.getFirst());
        LinearRing[] holes = new LinearRing[rings.size() - 1];
        for (int i = 1; i < rings.size(); i++) {
            holes[i - 1] = geometryFactory.createLinearRing(rings.get(i));
        }
        return geometryFactory.createPolygon(shell, holes);
    }

    private Coordinate[] parseRing(String zoneId, JsonNode ringNode) {
        if (!ringNode.isArray() || ringNode.size() < 4) {
            throw new IllegalStateException("Zone " + zoneId + " has ring with < 4 points");
        }
        List<Coordinate> coords = new ArrayList<>(ringNode.size() + 1);
        for (JsonNode pt : ringNode) {
            if (!pt.isArray() || pt.size() < 2) {
                throw new IllegalStateException("Zone " + zoneId + " has invalid coordinate tuple");
            }
            double lon = pt.get(0).asDouble();
            double lat = pt.get(1).asDouble();
            if (!Double.isFinite(lon) || !Double.isFinite(lat)) {
                throw new IllegalStateException("Zone " + zoneId + " has non-finite coordinate");
            }
            coords.add(new Coordinate(cleanZero(lon), cleanZero(lat)));
        }
        Coordinate first = coords.getFirst();
        Coordinate last = coords.getLast();
        if (!first.equals2D(last)) {
            coords.add(new Coordinate(first.x, first.y));
        }
        return coords.toArray(Coordinate[]::new);
    }

    private static boolean crossesAntimeridian(List<Coordinate[]> rings) {
        for (Coordinate[] ring : rings) {
            for (int i = 0; i < ring.length - 1; i++) {
                if (Math.abs(ring[i + 1].x - ring[i].x) > 180.0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double unwrapLonTo360(double lon) {
        if (lon < 0.0) {
            return BigDecimal.valueOf(lon).add(THREE_SIXTY).doubleValue();
        }
        return lon;
    }

    private static double cleanZero(double value) {
        return value == 0.0 ? 0.0 : value;
    }

    private Polygon createBox(double minLon, double maxLon, double minLat, double maxLat) {
        Coordinate[] coords =
                new Coordinate[] {
                    new Coordinate(minLon, minLat),
                    new Coordinate(maxLon, minLat),
                    new Coordinate(maxLon, maxLat),
                    new Coordinate(minLon, maxLat),
                    new Coordinate(minLon, minLat)
                };
        return geometryFactory.createPolygon(coords);
    }

    private JsonNode toGeoJsonNode(Geometry geometry) {
        ObjectNode root = objectMapper.createObjectNode();
        if (geometry instanceof Polygon polygon) {
            root.put("type", "Polygon");
            root.set("coordinates", serializePolygonRings(polygon));
        } else if (geometry instanceof MultiPolygon multiPolygon) {
            root.put("type", "MultiPolygon");
            ArrayNode polys = objectMapper.createArrayNode();
            for (int i = 0; i < multiPolygon.getNumGeometries(); i++) {
                polys.add(serializePolygonRings((Polygon) multiPolygon.getGeometryN(i)));
            }
            root.set("coordinates", polys);
        } else {
            throw new IllegalStateException(
                    "Unexpected normalized geometry type: " + geometry.getGeometryType());
        }
        return root;
    }

    private ArrayNode serializePolygonRings(Polygon polygon) {
        ArrayNode rings = objectMapper.createArrayNode();
        rings.add(serializeRing(polygon.getExteriorRing()));
        for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
            rings.add(serializeRing(polygon.getInteriorRingN(i)));
        }
        return rings;
    }

    private ArrayNode serializeRing(org.locationtech.jts.geom.LineString ring) {
        ArrayNode coords = objectMapper.createArrayNode();
        for (Coordinate coord : ring.getCoordinates()) {
            ArrayNode pt = objectMapper.createArrayNode();
            pt.add(cleanZero(coord.x));
            pt.add(cleanZero(coord.y));
            coords.add(pt);
        }
        return coords;
    }

    public record NormalizedGeometry(Geometry geometry, JsonNode geoJson) {}
}
