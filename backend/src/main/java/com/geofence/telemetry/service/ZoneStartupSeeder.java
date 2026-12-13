package com.geofence.telemetry.service;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class ZoneStartupSeeder implements ApplicationRunner {

    private final ZoneService zoneService;

    public ZoneStartupSeeder(ZoneService zoneService) {
        this.zoneService = zoneService;
    }

    @Override
    public void run(ApplicationArguments args) {
        zoneService.seedZones();
    }
}
