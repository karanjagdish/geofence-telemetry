package com.geofence.telemetry.service;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.repository.AlertRepository;
import com.geofence.telemetry.repository.AlertRepository.AlertAuditRow;
import com.geofence.telemetry.repository.AlertRepository.AlertRow;
import com.geofence.telemetry.service.AlertCursorCodec.AlertCursor;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertService {

    public static final int MAX_LIST_LIMIT = 500;
    private static final Set<String> VALID_STATUSES = Set.of("OPEN", "CLAIMED", "RESOLVED");

    private final AlertRepository alertRepository;

    public AlertService(AlertRepository alertRepository) {
        this.alertRepository = alertRepository;
    }

    @Transactional(readOnly = true)
    public AlertsPageView listAlerts(
            String statusParam,
            String assetIdParam,
            String zoneIdParam,
            int limit,
            String cursorParam) {
        String status = validateOptionalStatus(statusParam);
        validateLimit(limit);
        AlertCursor cursor = cursorParam != null ? AlertCursorCodec.decode(cursorParam) : null;
        String assetId = normalizeOptionalFilter(assetIdParam);
        String zoneId = normalizeOptionalFilter(zoneIdParam);

        List<AlertRow> rows =
                alertRepository.findAlerts(
                        status,
                        assetId,
                        zoneId,
                        cursor != null ? cursor.openedAt() : null,
                        cursor != null ? cursor.alertId() : null,
                        limit + 1);

        boolean hasMore = rows.size() > limit;
        List<AlertRow> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = null;
        if (hasMore) {
            AlertRow last = pageRows.get(limit - 1);
            nextCursor = AlertCursorCodec.encode(last.openedAt(), last.alertId());
        }
        List<AlertView> items = pageRows.stream().map(AlertService::toAlertView).toList();
        return new AlertsPageView(items, nextCursor);
    }

    @Transactional(readOnly = true)
    public AlertView getAlert(String alertId) {
        AlertRow row =
                alertRepository
                        .findByAlertId(alertId)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                ProblemCode.NOT_FOUND,
                                                "Alert not found: " + alertId));
        return toAlertView(row);
    }

    @Transactional(readOnly = true)
    public List<AlertAuditEntryView> getAlertAudit(String alertId) {
        if (!alertRepository.existsByAlertId(alertId)) {
            throw new ApiException(ProblemCode.NOT_FOUND, "Alert not found: " + alertId);
        }
        return alertRepository.findAuditByAlertId(alertId).stream()
                .map(AlertService::toAuditEntryView)
                .toList();
    }

    private static String validateOptionalStatus(String status) {
        if (status == null) {
            return null;
        }
        if (!VALID_STATUSES.contains(status)) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "status must be one of OPEN, CLAIMED, RESOLVED");
        }
        return status;
    }

    private static String normalizeOptionalFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED, "limit must be between 1 and " + MAX_LIST_LIMIT);
        }
    }

    private static AlertView toAlertView(AlertRow row) {
        return new AlertView(
                row.alertId(),
                row.assetId(),
                row.zoneId(),
                row.status(),
                row.openedAt(),
                row.triggerReportId(),
                row.triggerObservedAt(),
                row.claimedBy(),
                row.claimedAt(),
                row.resolvedBy(),
                row.resolvedAt(),
                row.resolutionNote());
    }

    private static AlertAuditEntryView toAuditEntryView(AlertAuditRow row) {
        return new AlertAuditEntryView(
                row.at(), row.actor(), row.action(), row.fromStatus(), row.toStatus());
    }

    public record AlertView(
            String alertId,
            String assetId,
            String zoneId,
            String status,
            Instant openedAt,
            String triggerReportId,
            Instant triggerObservedAt,
            String claimedBy,
            Instant claimedAt,
            String resolvedBy,
            Instant resolvedAt,
            String resolutionNote) {}

    public record AlertsPageView(List<AlertView> items, String nextCursor) {}

    public record AlertAuditEntryView(
            Instant at, String actor, String action, String fromStatus, String toStatus) {}
}
