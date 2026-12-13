package com.geofence.telemetry.service;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.repository.AlertRepository;
import com.geofence.telemetry.repository.AlertRepository.AlertAuditRow;
import com.geofence.telemetry.repository.AlertRepository.AlertRow;
import com.geofence.telemetry.security.AuthenticatedUser;
import com.geofence.telemetry.security.Role;
import com.geofence.telemetry.service.AlertCursorCodec.AlertCursor;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertService {

    public static final int MAX_LIST_LIMIT = 500;
    public static final int MAX_RESOLUTION_NOTE_LENGTH = 500;

    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_CLAIMED = "CLAIMED";
    private static final String STATUS_RESOLVED = "RESOLVED";
    private static final Set<String> VALID_STATUSES =
            Set.of(STATUS_OPEN, STATUS_CLAIMED, STATUS_RESOLVED);

    private static final String ACTION_CLAIMED = "CLAIMED";
    private static final String ACTION_RELEASED = "RELEASED";
    private static final String ACTION_RESOLVED = "RESOLVED";

    private final AlertRepository alertRepository;
    private final Counter claimedCounter;
    private final Counter releasedCounter;
    private final Counter resolvedCounter;
    private final Counter conflictCounter;

    public AlertService(AlertRepository alertRepository, MeterRegistry meterRegistry) {
        this.alertRepository = alertRepository;
        this.claimedCounter =
                Counter.builder("alerts.transitions")
                        .tag("action", "claimed")
                        .description("Number of alerts claimed")
                        .register(meterRegistry);
        this.releasedCounter =
                Counter.builder("alerts.transitions")
                        .tag("action", "released")
                        .description("Number of alerts released")
                        .register(meterRegistry);
        this.resolvedCounter =
                Counter.builder("alerts.transitions")
                        .tag("action", "resolved")
                        .description("Number of alerts resolved")
                        .register(meterRegistry);
        this.conflictCounter =
                Counter.builder("alerts.transitions")
                        .tag("action", "conflict")
                        .description("Number of alert workflow state conflicts")
                        .register(meterRegistry);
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

    @Transactional
    public AlertView claimAlert(String alertId, AuthenticatedUser caller) {
        AlertRow alert = lockAlertOrThrow(alertId);

        switch (alert.status()) {
            case STATUS_OPEN -> {
                Instant now = nowMicros();
                alertRepository.updateClaimed(alertId, caller.username(), now);
                alertRepository.insertAuditAndOutbox(
                        alertId,
                        now,
                        caller.username(),
                        ACTION_CLAIMED,
                        STATUS_OPEN,
                        STATUS_CLAIMED);
                claimedCounter.increment();
                return new AlertView(
                        alert.alertId(),
                        alert.assetId(),
                        alert.zoneId(),
                        STATUS_CLAIMED,
                        alert.openedAt(),
                        alert.triggerReportId(),
                        alert.triggerObservedAt(),
                        caller.username(),
                        now,
                        alert.resolvedBy(),
                        alert.resolvedAt(),
                        alert.resolutionNote());
            }
            case STATUS_CLAIMED -> {
                if (caller.username().equals(alert.claimedBy())) {
                    return toAlertView(alert);
                }
                conflictCounter.increment();
                throw new ApiException(
                        ProblemCode.ALERT_ALREADY_CLAIMED,
                        "Alert is already claimed by another operator");
            }
            case STATUS_RESOLVED -> {
                conflictCounter.increment();
                throw new ApiException(
                        ProblemCode.INVALID_STATE, "Resolved alerts cannot be claimed");
            }
            default ->
                    throw new IllegalStateException("Unexpected alert status: " + alert.status());
        }
    }

    @Transactional
    public AlertView releaseAlert(String alertId, AuthenticatedUser caller) {
        AlertRow alert = lockAlertOrThrow(alertId);

        if (!STATUS_CLAIMED.equals(alert.status())) {
            conflictCounter.increment();
            throw new ApiException(
                    ProblemCode.INVALID_STATE, "Only CLAIMED alerts can be released");
        }

        if (!isOwnerOrSupervisor(alert.claimedBy(), caller)) {
            throw new ApiException(
                    ProblemCode.NOT_ALERT_OWNER,
                    "Only the alert owner or a supervisor can release this alert");
        }

        Instant now = nowMicros();
        alertRepository.updateReleased(alertId);
        alertRepository.insertAuditAndOutbox(
                alertId, now, caller.username(), ACTION_RELEASED, STATUS_CLAIMED, STATUS_OPEN);
        releasedCounter.increment();
        return new AlertView(
                alert.alertId(),
                alert.assetId(),
                alert.zoneId(),
                STATUS_OPEN,
                alert.openedAt(),
                alert.triggerReportId(),
                alert.triggerObservedAt(),
                null,
                null,
                alert.resolvedBy(),
                alert.resolvedAt(),
                alert.resolutionNote());
    }

    @Transactional
    public AlertView resolveAlert(String alertId, String rawNote, AuthenticatedUser caller) {
        String trimmedNote = validateResolutionNote(rawNote);
        AlertRow alert = lockAlertOrThrow(alertId);

        switch (alert.status()) {
            case STATUS_RESOLVED -> {
                if (caller.username().equals(alert.resolvedBy())) {
                    return toAlertView(alert);
                }
                conflictCounter.increment();
                throw new ApiException(
                        ProblemCode.INVALID_STATE, "Alert is already resolved by another user");
            }
            case STATUS_OPEN -> {
                conflictCounter.increment();
                throw new ApiException(
                        ProblemCode.INVALID_STATE, "Alert must be claimed before resolving");
            }
            case STATUS_CLAIMED -> {
                if (!isOwnerOrSupervisor(alert.claimedBy(), caller)) {
                    throw new ApiException(
                            ProblemCode.NOT_ALERT_OWNER,
                            "Only the alert owner or a supervisor can resolve this alert");
                }
                Instant now = nowMicros();
                alertRepository.updateResolved(alertId, caller.username(), now, trimmedNote);
                alertRepository.insertAuditAndOutbox(
                        alertId,
                        now,
                        caller.username(),
                        ACTION_RESOLVED,
                        STATUS_CLAIMED,
                        STATUS_RESOLVED);
                resolvedCounter.increment();
                return new AlertView(
                        alert.alertId(),
                        alert.assetId(),
                        alert.zoneId(),
                        STATUS_RESOLVED,
                        alert.openedAt(),
                        alert.triggerReportId(),
                        alert.triggerObservedAt(),
                        alert.claimedBy(),
                        alert.claimedAt(),
                        caller.username(),
                        now,
                        trimmedNote);
            }
            default ->
                    throw new IllegalStateException("Unexpected alert status: " + alert.status());
        }
    }

    private AlertRow lockAlertOrThrow(String alertId) {
        return alertRepository
                .findByAlertIdForUpdate(alertId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        ProblemCode.NOT_FOUND, "Alert not found: " + alertId));
    }

    private static boolean isOwnerOrSupervisor(String claimedBy, AuthenticatedUser caller) {
        return caller.role() == Role.SUPERVISOR || caller.username().equals(claimedBy);
    }

    private static String validateResolutionNote(String rawNote) {
        if (rawNote == null || rawNote.length() > MAX_RESOLUTION_NOTE_LENGTH) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "Resolution note must be non-blank and at most 500 characters");
        }
        String trimmed = rawNote.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(
                    ProblemCode.VALIDATION_FAILED,
                    "Resolution note must be non-blank and at most 500 characters");
        }
        return trimmed;
    }

    private static Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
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
