package com.geofence.telemetry.controller.dto;

public record LoginResponse(
        String accessToken, String tokenType, long expiresInSec, UserSummary user) {

    public record UserSummary(String username, String role) {}
}
