package com.geofence.telemetry.security;

public record AuthenticatedUser(String username, Role role) {}
