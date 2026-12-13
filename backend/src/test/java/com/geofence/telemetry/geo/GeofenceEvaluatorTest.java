package com.geofence.telemetry.geo;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

class GeofenceEvaluatorTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final GeofenceEvaluator evaluator =
            new JtsGeofenceEvaluator(
                    ZoneGeoJsonLoader.defaultLoader(
                            new ObjectMapper(), new DefaultResourceLoader()),
                    meterRegistry);

    @Test
    void z02ClockwiseNormalizedPolygonEvaluatesInteriorAndExterior() {
        assertThat(evaluator.matchingZoneIds(35.3, 171.0)).containsExactly("Z-02");
        assertThat(evaluator.matchingZoneIds(10.0, 10.0)).isEmpty();
        assertThat(evaluator.matchingZoneIds(35.9, 171.0)).isEmpty();
    }

    @Test
    void z03PolygonWithHoleExcludesPointsInsideHole() {
        // Inside outer ring, outside hole
        assertThat(evaluator.matchingZoneIds(39.5, 172.7)).containsExactly("Z-03");
        // Strictly inside hole [173.0..173.4] x [39.4..39.8]
        assertThat(evaluator.matchingZoneIds(39.6, 173.2)).isEmpty();
    }

    @Test
    void z08AntimeridianSplitMatchesWestEastAndSeamCoordinates() {
        assertThat(evaluator.matchingZoneIds(34.5, 179.6)).containsExactly("Z-08");
        assertThat(evaluator.matchingZoneIds(34.5, -179.6)).containsExactly("Z-08");
        assertThat(evaluator.matchingZoneIds(34.5, 180.0)).containsExactly("Z-08");
        assertThat(evaluator.matchingZoneIds(34.5, -180.0)).containsExactly("Z-08");

        assertThat(evaluator.matchingZoneIds(34.5, 0.0)).isEmpty();
        assertThat(evaluator.matchingZoneIds(34.5, 179.2)).isEmpty();
        assertThat(evaluator.matchingZoneIds(34.5, -179.3)).isEmpty();
    }

    @Test
    void z06MultiPolygonAndZ07ConcaveLShapeEvaluateAccurately() {
        // Z-06: two islands
        assertThat(evaluator.matchingZoneIds(33.25, 167.25)).containsExactly("Z-06");
        assertThat(evaluator.matchingZoneIds(33.5, 168.15)).containsExactly("Z-06");
        // Gap between islands
        assertThat(evaluator.matchingZoneIds(33.3, 167.7)).isEmpty();

        // Z-07: L-shape arms vs concave notch [176.6..177.2] x [36.4..37.0]
        assertThat(evaluator.matchingZoneIds(36.2, 176.8)).containsExactly("Z-07");
        assertThat(evaluator.matchingZoneIds(36.8, 176.3)).containsExactly("Z-07");
        assertThat(evaluator.matchingZoneIds(36.8, 176.9)).isEmpty();
    }

    @Test
    void overlappingZonesZ04AndZ05ReturnDeterministicSortedMatches() {
        assertThat(evaluator.matchingZoneIds(32.6, 174.8)).containsExactly("Z-04", "Z-05");
        assertThat(evaluator.matchingZoneIds(32.2, 174.3)).containsExactly("Z-04");
        assertThat(evaluator.matchingZoneIds(33.0, 175.3)).containsExactly("Z-05");
    }

    @Test
    void advisoryZonesAppearInEvaluateButAreExcludedFromRestrictedIds() {
        List<MatchedZone> z09Matches = evaluator.evaluate(40.8, 169.9);
        assertThat(z09Matches)
                .containsExactly(new MatchedZone("Z-09", "India Advisory", ZoneClass.ADVISORY));
        assertThat(evaluator.matchingZoneIds(40.8, 169.9)).containsExactly("Z-09");
        assertThat(evaluator.matchingRestrictedZoneIds(40.8, 169.9)).isEmpty();

        List<MatchedZone> z10Matches = evaluator.evaluate(36.5, 172.1);
        assertThat(z10Matches)
                .containsExactly(new MatchedZone("Z-10", "Juliet Advisory", ZoneClass.ADVISORY));
        assertThat(evaluator.matchingZoneIds(36.5, 172.1)).containsExactly("Z-10");
        assertThat(evaluator.matchingRestrictedZoneIds(36.5, 172.1)).isEmpty();
    }

    @Test
    void recordsMicrometerTimerAndIgnoresInvalidCoordinates() {
        assertThat(evaluator.evaluate(Double.NaN, 170.0)).isEmpty();
        assertThat(evaluator.evaluate(95.0, 170.0)).isEmpty();
        assertThat(evaluator.evaluate(38.3, 168.4)).hasSize(1);

        assertThat(meterRegistry.get("geofence.eval.duration").timer().count()).isEqualTo(3L);
    }
}
