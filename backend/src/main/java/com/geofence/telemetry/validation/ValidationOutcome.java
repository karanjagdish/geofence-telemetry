package com.geofence.telemetry.validation;

public sealed interface ValidationOutcome
        permits ValidationOutcome.Valid, ValidationOutcome.Rejected {

    int lineNumber();

    record Valid(int lineNumber, ValidatedReport report) implements ValidationOutcome {}

    record Rejected(int lineNumber, RejectionCode code, String detail, String rawLine)
            implements ValidationOutcome {}
}
