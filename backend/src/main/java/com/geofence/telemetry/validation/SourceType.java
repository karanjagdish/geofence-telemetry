package com.geofence.telemetry.validation;

/** Canonical telemetry source classification introduced in v1.1.0 (CR-1). */
public enum SourceType {
    SATELLITE,
    GROUND,
    MOBILE,
    UNKNOWN;

    public static SourceType fromSource(String source) {
        if (source == null) {
            return UNKNOWN;
        }
        if (source.startsWith("SAT")) {
            return SATELLITE;
        }
        if (source.startsWith("GND")) {
            return GROUND;
        }
        if (source.startsWith("MOB")) {
            return MOBILE;
        }
        return UNKNOWN;
    }

    public static SourceType parseExact(String value) {
        if (value == null) {
            return null;
        }
        for (SourceType candidate : values()) {
            if (candidate.name().equals(value)) {
                return candidate;
            }
        }
        return null;
    }

    public static SourceType resolve(String persistedSourceType, String rawSource) {
        SourceType parsed = parseExact(persistedSourceType);
        return parsed != null ? parsed : fromSource(rawSource);
    }
}
