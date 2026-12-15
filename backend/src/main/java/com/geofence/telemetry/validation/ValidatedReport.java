package com.geofence.telemetry.validation;

import java.time.Instant;

public record ValidatedReport(
        String reportId,
        String assetId,
        String kind,
        Instant observedAt,
        double lat,
        double lon,
        Double speedKn,
        Double headingDeg,
        String source,
        SourceType sourceType,
        boolean anomalous) {}
