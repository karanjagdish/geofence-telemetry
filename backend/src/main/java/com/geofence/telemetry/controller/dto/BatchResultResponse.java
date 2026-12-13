package com.geofence.telemetry.controller.dto;

import java.util.List;

public record BatchResultResponse(
        int received,
        int accepted,
        int duplicates,
        int rejected,
        List<BatchRejectionItem> rejections) {

    public record BatchRejectionItem(int line, String code, String detail) {}
}
