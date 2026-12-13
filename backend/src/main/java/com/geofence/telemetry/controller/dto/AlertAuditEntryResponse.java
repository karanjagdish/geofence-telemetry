package com.geofence.telemetry.controller.dto;

import java.time.Instant;

public record AlertAuditEntryResponse(
        Instant at, String actor, String action, String fromStatus, String toStatus) {}
