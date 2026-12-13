package com.geofence.telemetry.controller;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.controller.dto.AlertAuditEntryResponse;
import com.geofence.telemetry.controller.dto.AlertAuditResponse;
import com.geofence.telemetry.controller.dto.AlertResolveRequest;
import com.geofence.telemetry.controller.dto.AlertResponse;
import com.geofence.telemetry.controller.dto.AlertsPageResponse;
import com.geofence.telemetry.security.AuthenticatedUser;
import com.geofence.telemetry.service.AlertService;
import com.geofence.telemetry.service.AlertService.AlertView;
import com.geofence.telemetry.service.AlertService.AlertsPageView;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    private final AlertService alertService;

    public AlertController(AlertService alertService) {
        this.alertService = alertService;
    }

    @GetMapping
    public ResponseEntity<AlertsPageResponse> listAlerts(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "assetId", required = false) String assetId,
            @RequestParam(name = "zoneId", required = false) String zoneId,
            @RequestParam(name = "limit", defaultValue = "100") int limit,
            @RequestParam(name = "cursor", required = false) String cursor) {
        AlertsPageView page = alertService.listAlerts(status, assetId, zoneId, limit, cursor);
        List<AlertResponse> items = page.items().stream().map(AlertController::toResponse).toList();
        return ResponseEntity.ok(new AlertsPageResponse(items, page.nextCursor()));
    }

    @GetMapping("/{alertId}")
    public ResponseEntity<AlertResponse> getAlert(@PathVariable String alertId) {
        AlertView alert = alertService.getAlert(alertId);
        return ResponseEntity.ok(toResponse(alert));
    }

    @GetMapping("/{alertId}/audit")
    public ResponseEntity<AlertAuditResponse> getAlertAudit(@PathVariable String alertId) {
        List<AlertAuditEntryResponse> items =
                alertService.getAlertAudit(alertId).stream()
                        .map(
                                e ->
                                        new AlertAuditEntryResponse(
                                                e.at(),
                                                e.actor(),
                                                e.action(),
                                                e.fromStatus(),
                                                e.toStatus()))
                        .toList();
        return ResponseEntity.ok(new AlertAuditResponse(items));
    }

    @PostMapping("/{alertId}/claim")
    public ResponseEntity<AlertResponse> claimAlert(
            @PathVariable String alertId, @AuthenticationPrincipal AuthenticatedUser caller) {
        AlertView alert = alertService.claimAlert(alertId, requireCaller(caller));
        return ResponseEntity.ok(toResponse(alert));
    }

    @PostMapping("/{alertId}/release")
    public ResponseEntity<AlertResponse> releaseAlert(
            @PathVariable String alertId, @AuthenticationPrincipal AuthenticatedUser caller) {
        AlertView alert = alertService.releaseAlert(alertId, requireCaller(caller));
        return ResponseEntity.ok(toResponse(alert));
    }

    @PostMapping("/{alertId}/resolve")
    public ResponseEntity<AlertResponse> resolveAlert(
            @PathVariable String alertId,
            @RequestBody AlertResolveRequest request,
            @AuthenticationPrincipal AuthenticatedUser caller) {
        String note =
                request.note() != null && request.note().isTextual()
                        ? request.note().asText()
                        : null;
        AlertView alert = alertService.resolveAlert(alertId, note, requireCaller(caller));
        return ResponseEntity.ok(toResponse(alert));
    }

    private static AuthenticatedUser requireCaller(AuthenticatedUser caller) {
        if (caller == null) {
            throw new ApiException(ProblemCode.UNAUTHENTICATED, "Authentication required");
        }
        return caller;
    }

    private static AlertResponse toResponse(AlertView view) {
        return new AlertResponse(
                view.alertId(),
                view.assetId(),
                view.zoneId(),
                view.status(),
                view.openedAt(),
                view.triggerReportId(),
                view.triggerObservedAt(),
                view.claimedBy(),
                view.claimedAt(),
                view.resolvedBy(),
                view.resolvedAt(),
                view.resolutionNote());
    }
}
