package com.geofence.telemetry.validation;

public interface ReportValidator {

    ValidationOutcome validateLine(int lineNumber, String rawLine);
}
