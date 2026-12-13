package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.HealthResponse;
import com.geofence.telemetry.service.HealthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping("/health")
    public ResponseEntity<HealthResponse> health() {
        healthService.verifyDatabaseReady();
        return ResponseEntity.ok(new HealthResponse("UP"));
    }
}
