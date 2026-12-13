package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.ZoneItemResponse;
import com.geofence.telemetry.controller.dto.ZonesResponse;
import com.geofence.telemetry.service.ZoneService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/zones")
public class ZoneController {

    private final ZoneService zoneService;

    public ZoneController(ZoneService zoneService) {
        this.zoneService = zoneService;
    }

    @GetMapping
    public ResponseEntity<ZonesResponse> listZones() {
        List<ZoneItemResponse> items =
                zoneService.listZones().stream()
                        .map(
                                zone ->
                                        new ZoneItemResponse(
                                                zone.zoneId(),
                                                zone.name(),
                                                zone.zoneClass(),
                                                zone.geometry()))
                        .toList();
        return ResponseEntity.ok(new ZonesResponse(items));
    }
}
