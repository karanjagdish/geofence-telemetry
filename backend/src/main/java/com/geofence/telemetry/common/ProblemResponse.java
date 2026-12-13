package com.geofence.telemetry.common;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProblemResponse(
        String type, String title, int status, String code, String detail, String instance) {

    public static ProblemResponse of(ProblemCode code, String detail, String instance) {
        return new ProblemResponse(
                "about:blank", code.title(), code.status().value(), code.name(), detail, instance);
    }

    public static ProblemResponse of(
            int status, String title, String code, String detail, String instance) {
        return new ProblemResponse("about:blank", title, status, code, detail, instance);
    }
}
