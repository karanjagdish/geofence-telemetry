package com.geofence.telemetry.geo;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.springframework.stereotype.Component;

@Component
public class JtsGeofenceEvaluator implements GeofenceEvaluator {

    private static final int WGS84_SRID = 4326;

    private final GeometryFactory geometryFactory =
            new GeometryFactory(new PrecisionModel(), WGS84_SRID);
    private final List<CompiledZone> compiledZones;
    private final List<ZoneDefinition> zoneDefinitions;
    private final Timer evalTimer;

    public JtsGeofenceEvaluator(ZoneGeoJsonLoader loader, MeterRegistry meterRegistry) {
        List<ZoneDefinition> loaded = loader.loadZones();
        List<CompiledZone> compiled = new ArrayList<>(loaded.size());
        Point warmupPoint = geometryFactory.createPoint(new Coordinate(0.0, 0.0));
        for (ZoneDefinition zone : loaded) {
            PreparedGeometry prepared = PreparedGeometryFactory.prepare(zone.geometry());
            // Warm up lazy JTS spatial indexers on startup so concurrent covers() calls are
            // thread-safe.
            prepared.covers(warmupPoint);
            compiled.add(new CompiledZone(zone, zone.geometry().getEnvelopeInternal(), prepared));
        }
        this.zoneDefinitions = loaded;
        this.compiledZones = List.copyOf(compiled);
        this.evalTimer =
                Timer.builder("geofence.eval.duration")
                        .description("Time spent evaluating a point against compiled geofences")
                        .register(meterRegistry);
    }

    @Override
    public List<MatchedZone> evaluate(double lat, double lon) {
        long startNanos = System.nanoTime();
        try {
            if (!Double.isFinite(lat)
                    || !Double.isFinite(lon)
                    || lat < -90.0
                    || lat > 90.0
                    || lon < -180.0
                    || lon > 180.0) {
                return List.of();
            }

            Point point = geometryFactory.createPoint(new Coordinate(lon, lat));
            List<MatchedZone> matches = new ArrayList<>(2);
            for (CompiledZone zone : compiledZones) {
                if (zone.envelope().contains(lon, lat) && zone.prepared().covers(point)) {
                    ZoneDefinition def = zone.definition();
                    matches.add(new MatchedZone(def.zoneId(), def.name(), def.zoneClass()));
                }
            }
            return List.copyOf(matches);
        } finally {
            evalTimer.record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        }
    }

    @Override
    public List<ZoneDefinition> loadedZones() {
        return zoneDefinitions;
    }

    private record CompiledZone(
            ZoneDefinition definition, Envelope envelope, PreparedGeometry prepared) {}
}
