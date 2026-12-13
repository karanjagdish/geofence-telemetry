package com.geofence.telemetry.geo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

@Component
public class ZoneGeoJsonLoader {

    public static final String DEFAULT_ZONES_LOCATION = "classpath:data/zones.geojson";

    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;
    private final String zonesLocation;
    private final ZoneGeoJsonNormalizer normalizer;

    public ZoneGeoJsonLoader(
            ObjectMapper objectMapper,
            ResourceLoader resourceLoader,
            @Value("${app.zones.geojson-location:" + DEFAULT_ZONES_LOCATION + "}")
                    String zonesLocation) {
        this.objectMapper = objectMapper;
        this.resourceLoader = resourceLoader;
        this.zonesLocation = zonesLocation;
        this.normalizer = new ZoneGeoJsonNormalizer(objectMapper);
    }

    public static ZoneGeoJsonLoader defaultLoader(
            ObjectMapper objectMapper, ResourceLoader resourceLoader) {
        return new ZoneGeoJsonLoader(objectMapper, resourceLoader, DEFAULT_ZONES_LOCATION);
    }

    public List<ZoneDefinition> loadZones() {
        Resource resource = resourceLoader.getResource(zonesLocation);
        try (InputStream is = resource.getInputStream()) {
            return parseFeatureCollection(is);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Failed to load zones GeoJSON from " + zonesLocation, ex);
        }
    }

    List<ZoneDefinition> parseFeatureCollection(InputStream inputStream) throws IOException {
        JsonNode root = objectMapper.readTree(inputStream);
        JsonNode features = root.get("features");
        if (features == null || !features.isArray()) {
            throw new IllegalStateException("Zones GeoJSON must contain a 'features' array");
        }

        List<ZoneDefinition> zones = new ArrayList<>(features.size());
        Set<String> seenIds = new HashSet<>();
        for (JsonNode feature : features) {
            JsonNode props = feature.path("properties");
            String zoneId = props.path("zoneId").asText("").trim();
            String name = props.path("name").asText("").trim();
            String rawClass =
                    props.hasNonNull("class")
                            ? props.path("class").asText("")
                            : props.path("zoneClass").asText("");
            if (zoneId.isEmpty() || name.isEmpty() || rawClass.isEmpty()) {
                throw new IllegalStateException(
                        "Zone feature is missing required properties (zoneId, name, class)");
            }
            if (!seenIds.add(zoneId)) {
                throw new IllegalStateException("Duplicate zoneId in zones GeoJSON: " + zoneId);
            }

            ZoneClass zoneClass = ZoneClass.valueOf(rawClass.trim());
            ZoneGeoJsonNormalizer.NormalizedGeometry normalized =
                    normalizer.normalize(zoneId, feature.get("geometry"));

            zones.add(
                    new ZoneDefinition(
                            zoneId, name, zoneClass, normalized.geoJson(), normalized.geometry()));
        }

        zones.sort(Comparator.comparing(ZoneDefinition::zoneId));
        return List.copyOf(zones);
    }
}
