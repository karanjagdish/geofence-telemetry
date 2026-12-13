package com.geofence.telemetry.controller.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record AlertResolveRequest(JsonNode note) {}
