package com.geofence.telemetry.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.geo.GeofenceEvaluator;
import com.geofence.telemetry.geo.ZoneDefinition;
import com.geofence.telemetry.repository.ZoneRecord;
import com.geofence.telemetry.repository.ZoneRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ZoneService {

    private static final Logger log = LoggerFactory.getLogger(ZoneService.class);

    private final GeofenceEvaluator geofenceEvaluator;
    private final ZoneRepository zoneRepository;
    private final ObjectMapper objectMapper;

    public ZoneService(
            GeofenceEvaluator geofenceEvaluator,
            ZoneRepository zoneRepository,
            ObjectMapper objectMapper) {
        this.geofenceEvaluator = geofenceEvaluator;
        this.zoneRepository = zoneRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void seedZones() {
        List<ZoneDefinition> zones = geofenceEvaluator.loadedZones();
        List<ZoneRecord> records = zones.stream().map(this::toRecord).toList();
        zoneRepository.upsertAll(records);
        log.info("Seeded {} normalized geofence zones", records.size());
    }

    @Transactional(readOnly = true)
    public List<ZoneView> listZones() {
        return zoneRepository.findAllOrderByZoneId().stream().map(this::toView).toList();
    }

    private ZoneRecord toRecord(ZoneDefinition zone) {
        try {
            String geojson = objectMapper.writeValueAsString(zone.geometryJson());
            return new ZoneRecord(zone.zoneId(), zone.name(), zone.zoneClass(), geojson);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(
                    "Failed to serialize normalized GeoJSON for zone " + zone.zoneId(), ex);
        }
    }

    private ZoneView toView(ZoneRecord record) {
        try {
            JsonNode geometry = objectMapper.readTree(record.geojson());
            return new ZoneView(record.zoneId(), record.name(), record.zoneClass(), geometry);
        } catch (JsonProcessingException ex) {
            throw new ApiException(
                    ProblemCode.INTERNAL_ERROR, "Failed to read stored zone geometry", ex);
        }
    }
}
