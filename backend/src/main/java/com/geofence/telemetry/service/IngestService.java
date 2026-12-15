package com.geofence.telemetry.service;

import static net.logstash.logback.argument.StructuredArguments.kv;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.geo.GeofenceEvaluator;
import com.geofence.telemetry.geo.MatchedZone;
import com.geofence.telemetry.geo.ZoneClass;
import com.geofence.telemetry.repository.IngestRepository;
import com.geofence.telemetry.repository.IngestRepository.AlertInsertRow;
import com.geofence.telemetry.repository.IngestRepository.AlertOpenedEvent;
import com.geofence.telemetry.repository.IngestRepository.AssetCurrentRecord;
import com.geofence.telemetry.repository.IngestRepository.AssetCurrentUpsertRow;
import com.geofence.telemetry.repository.IngestRepository.RejectedReportRow;
import com.geofence.telemetry.repository.IngestRepository.ReportRow;
import com.geofence.telemetry.validation.ReportValidator;
import com.geofence.telemetry.validation.ValidatedReport;
import com.geofence.telemetry.validation.ValidationOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    private static final int STATS_BUCKET_COUNT = 16;

    private final ReportValidator reportValidator;
    private final GeofenceEvaluator geofenceEvaluator;
    private final IngestRepository ingestRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Counter acceptedCounter;
    private final Counter duplicateCounter;
    private final Counter rejectedCounter;
    private final Counter anomaliesCounter;
    private final Timer batchDurationTimer;

    public IngestService(
            ReportValidator reportValidator,
            GeofenceEvaluator geofenceEvaluator,
            IngestRepository ingestRepository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.reportValidator = reportValidator;
        this.geofenceEvaluator = geofenceEvaluator;
        this.ingestRepository = ingestRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.acceptedCounter =
                Counter.builder("telemetry.ingest.lines")
                        .tag("outcome", "accepted")
                        .description("Number of accepted telemetry lines")
                        .register(meterRegistry);
        this.duplicateCounter =
                Counter.builder("telemetry.ingest.lines")
                        .tag("outcome", "duplicate")
                        .description("Number of duplicate telemetry lines")
                        .register(meterRegistry);
        this.rejectedCounter =
                Counter.builder("telemetry.ingest.lines")
                        .tag("outcome", "rejected")
                        .description("Number of rejected telemetry lines")
                        .register(meterRegistry);
        this.anomaliesCounter =
                Counter.builder("telemetry.ingest.anomalies")
                        .description("Number of contract-valid anomalous telemetry lines")
                        .register(meterRegistry);
        this.batchDurationTimer =
                Timer.builder("telemetry.ingest.batch.duration")
                        .description("End-to-end duration of telemetry batch ingestion")
                        .register(meterRegistry);
    }

    public BatchIngestResult ingestBatch(List<String> nonEmptyLines) {
        long startNanos = System.nanoTime();
        int received = nonEmptyLines.size();
        if (received == 0) {
            long elapsedNanos = System.nanoTime() - startNanos;
            batchDurationTimer.record(elapsedNanos, TimeUnit.NANOSECONDS);
            emitSummaryLog(0, 0, 0, 0, 0, 0, elapsedNanos);
            return new BatchIngestResult(0, 0, 0, 0, List.of());
        }

        // Pre-DB: strict stateless validation + in-memory JTS geofence evaluation.
        PreDbValidationResult preDb = validateAndGeofence(nonEmptyLines);

        // Single atomic DB transaction for R1-R3, R5, R6.
        DbWriteSummary dbSummary =
                transactionTemplate.execute(status -> persistBatchAtomically(received, preDb));
        if (dbSummary == null) {
            throw new IllegalStateException("Batch ingest transaction returned null summary");
        }

        int totalDuplicates = preDb.inBatchDuplicates() + dbSummary.dbDuplicates();
        int rejected = preDb.rejectedRows().size();

        acceptedCounter.increment(dbSummary.accepted());
        duplicateCounter.increment(totalDuplicates);
        rejectedCounter.increment(rejected);
        if (preDb.anomaliesCount() > 0) {
            anomaliesCounter.increment(preDb.anomaliesCount());
        }

        long elapsedNanos = System.nanoTime() - startNanos;
        batchDurationTimer.record(elapsedNanos, TimeUnit.NANOSECONDS);
        emitSummaryLog(
                received,
                dbSummary.accepted(),
                totalDuplicates,
                rejected,
                dbSummary.alertsOpened(),
                preDb.anomaliesCount(),
                elapsedNanos);

        return new BatchIngestResult(
                received, dbSummary.accepted(), totalDuplicates, rejected, preDb.rejections());
    }

    private PreDbValidationResult validateAndGeofence(List<String> nonEmptyLines) {
        List<BatchRejection> rejections = new ArrayList<>();
        List<RejectedReportRow> rejectedRows = new ArrayList<>();
        Map<String, EvaluatedReport> uniqueValidByReportId =
                new LinkedHashMap<>(nonEmptyLines.size());
        int inBatchDuplicates = 0;
        int anomaliesCount = 0;

        for (int i = 0; i < nonEmptyLines.size(); i++) {
            int lineNumber = i + 1;
            ValidationOutcome outcome =
                    reportValidator.validateLine(lineNumber, nonEmptyLines.get(i));
            switch (outcome) {
                case ValidationOutcome.Rejected r -> {
                    rejections.add(new BatchRejection(r.lineNumber(), r.code().name(), r.detail()));
                    rejectedRows.add(
                            new RejectedReportRow(r.code().name(), r.detail(), r.rawLine()));
                }
                case ValidationOutcome.Valid v -> {
                    ValidatedReport report = v.report();
                    if (report.anomalous()) {
                        anomaliesCount++;
                    }
                    if (!uniqueValidByReportId.containsKey(report.reportId())) {
                        List<MatchedZone> matchedZones =
                                geofenceEvaluator.evaluate(report.lat(), report.lon());
                        List<String> allZoneIds =
                                matchedZones.stream().map(MatchedZone::zoneId).sorted().toList();
                        List<String> restrictedZoneIds =
                                matchedZones.stream()
                                        .filter(zone -> zone.zoneClass() == ZoneClass.RESTRICTED)
                                        .map(MatchedZone::zoneId)
                                        .sorted()
                                        .toList();
                        uniqueValidByReportId.put(
                                report.reportId(),
                                new EvaluatedReport(report, allZoneIds, restrictedZoneIds));
                    } else {
                        inBatchDuplicates++;
                    }
                }
            }
        }

        return new PreDbValidationResult(
                List.copyOf(uniqueValidByReportId.values()),
                inBatchDuplicates,
                anomaliesCount,
                rejections,
                rejectedRows);
    }

    private DbWriteSummary persistBatchAtomically(int received, PreDbValidationResult preDb) {
        Instant batchNow = Instant.now();
        List<EvaluatedReport> candidates = preDb.uniqueCandidates();
        int accepted = 0;
        int dbDuplicates = 0;
        int alertsOpened = 0;

        if (!candidates.isEmpty()) {
            List<String> sortedDistinctAssetIds =
                    candidates.stream().map(c -> c.report().assetId()).distinct().sorted().toList();
            ingestRepository.acquireAssetLocks(sortedDistinctAssetIds);

            List<ReportRow> reportRows =
                    candidates.stream().map(c -> toReportRow(c.report())).toList();
            Set<String> insertedReportIds =
                    ingestRepository.insertReportsIdempotently(reportRows, batchNow);

            accepted = insertedReportIds.size();
            dbDuplicates = candidates.size() - accepted;

            if (accepted > 0) {
                List<EvaluatedReport> newlyAccepted =
                        candidates.stream()
                                .filter(c -> insertedReportIds.contains(c.report().reportId()))
                                .toList();
                alertsOpened = applyEventTimeStateAndAlerts(newlyAccepted, batchNow);
            }
        }

        if (!preDb.rejectedRows().isEmpty()) {
            ingestRepository.insertRejectedReports(preDb.rejectedRows(), batchNow);
        }

        int totalDuplicates = preDb.inBatchDuplicates() + dbDuplicates;
        int rejected = preDb.rejectedRows().size();
        int bucketId = Math.floorMod(ThreadLocalRandom.current().nextInt(), STATS_BUCKET_COUNT);
        ingestRepository.incrementStatsBucket(
                bucketId, received, accepted, totalDuplicates, rejected);

        return new DbWriteSummary(accepted, dbDuplicates, alertsOpened);
    }

    private int applyEventTimeStateAndAlerts(
            List<EvaluatedReport> newlyAccepted, Instant batchNow) {
        List<String> assetIds =
                newlyAccepted.stream().map(c -> c.report().assetId()).distinct().sorted().toList();
        Map<String, AssetCurrentRecord> existingStates =
                ingestRepository.findCurrentStatesByAssetIds(assetIds);

        Map<String, List<EvaluatedReport>> byAsset = new LinkedHashMap<>(assetIds.size());
        for (EvaluatedReport report : newlyAccepted) {
            byAsset.computeIfAbsent(report.report().assetId(), ignored -> new ArrayList<>())
                    .add(report);
        }

        List<AssetCurrentUpsertRow> currentUpserts = new ArrayList<>(byAsset.size());
        List<AlertInsertRow> candidateAlerts = new ArrayList<>();

        for (Map.Entry<String, List<EvaluatedReport>> entry : byAsset.entrySet()) {
            String assetId = entry.getKey();
            List<EvaluatedReport> assetReports = entry.getValue();
            assetReports.sort(
                    Comparator.comparing((EvaluatedReport r) -> r.report().observedAt())
                            .thenComparing(r -> r.report().reportId()));

            AssetCurrentRecord existing = existingStates.get(assetId);
            Instant runningObservedAt = existing != null ? existing.observedAt() : null;
            String runningReportId = existing != null ? existing.reportId() : null;
            Set<String> runningZoneIds =
                    existing != null ? parseZoneIds(existing.zoneIdsJson()) : Set.of();
            EvaluatedReport winningReport = null;

            for (EvaluatedReport candidate : assetReports) {
                ValidatedReport report = candidate.report();
                if (isOlderThanCurrent(report, runningObservedAt, runningReportId)) {
                    continue;
                }

                for (String restrictedZoneId : candidate.restrictedZoneIds()) {
                    if (!runningZoneIds.contains(restrictedZoneId)) {
                        candidateAlerts.add(
                                new AlertInsertRow(
                                        UUID.randomUUID().toString(),
                                        assetId,
                                        restrictedZoneId,
                                        batchNow,
                                        report.reportId(),
                                        report.observedAt()));
                    }
                }

                runningObservedAt = report.observedAt();
                runningReportId = report.reportId();
                runningZoneIds = new LinkedHashSet<>(candidate.allZoneIds());
                winningReport = candidate;
            }

            if (winningReport != null) {
                ValidatedReport r = winningReport.report();
                currentUpserts.add(
                        new AssetCurrentUpsertRow(
                                r.assetId(),
                                r.reportId(),
                                r.observedAt(),
                                r.lat(),
                                r.lon(),
                                r.kind(),
                                r.speedKn(),
                                r.headingDeg(),
                                r.source(),
                                r.sourceType().name(),
                                serializeZoneIds(winningReport.allZoneIds())));
            }
        }

        if (!currentUpserts.isEmpty()) {
            ingestRepository.upsertAssetCurrent(currentUpserts, batchNow);
        }

        if (candidateAlerts.isEmpty()) {
            return 0;
        }

        Set<String> insertedAlertIds = ingestRepository.insertAlertsIdempotently(candidateAlerts);
        if (insertedAlertIds.isEmpty()) {
            return 0;
        }

        List<AlertOpenedEvent> openedEvents =
                candidateAlerts.stream()
                        .filter(a -> insertedAlertIds.contains(a.alertId()))
                        .map(a -> new AlertOpenedEvent(a.alertId(), a.openedAt()))
                        .toList();
        ingestRepository.insertOpenedAuditAndOutbox(openedEvents);
        return openedEvents.size();
    }

    private static boolean isOlderThanCurrent(
            ValidatedReport candidate, Instant currentObservedAt, String currentReportId) {
        if (currentObservedAt == null) {
            return false;
        }
        int timeCmp = candidate.observedAt().compareTo(currentObservedAt);
        if (timeCmp != 0) {
            return timeCmp < 0;
        }
        return candidate.reportId().compareTo(currentReportId) < 0;
    }

    private Set<String> parseZoneIds(String zoneIdsJson) {
        if (zoneIdsJson == null || zoneIdsJson.isBlank()) {
            return Set.of();
        }
        try {
            JsonNode node = objectMapper.readTree(zoneIdsJson);
            if (!node.isArray() || node.isEmpty()) {
                return Set.of();
            }
            Set<String> zoneIds = new LinkedHashSet<>(node.size());
            for (JsonNode item : node) {
                if (item.isTextual()) {
                    zoneIds.add(item.asText());
                }
            }
            return zoneIds;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to parse stored asset_current.zone_ids", ex);
        }
    }

    private String serializeZoneIds(List<String> zoneIds) {
        try {
            return objectMapper.writeValueAsString(zoneIds);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize zone_ids", ex);
        }
    }

    private static ReportRow toReportRow(ValidatedReport report) {
        return new ReportRow(
                report.reportId(),
                report.assetId(),
                report.kind(),
                report.observedAt(),
                report.lat(),
                report.lon(),
                report.speedKn(),
                report.headingDeg(),
                report.source(),
                report.sourceType().name());
    }

    private void emitSummaryLog(
            int batchSize,
            int accepted,
            int duplicates,
            int rejected,
            int alertsOpened,
            int anomalies,
            long elapsedNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        log.info(
                "Ingested telemetry batch {} {} {} {} {} {} {}",
                kv("batchSize", batchSize),
                kv("accepted", accepted),
                kv("duplicates", duplicates),
                kv("rejected", rejected),
                kv("alertsOpened", alertsOpened),
                kv("anomalies", anomalies),
                kv("durationMs", durationMs));
    }

    private record EvaluatedReport(
            ValidatedReport report, List<String> allZoneIds, List<String> restrictedZoneIds) {}

    private record PreDbValidationResult(
            List<EvaluatedReport> uniqueCandidates,
            int inBatchDuplicates,
            int anomaliesCount,
            List<BatchRejection> rejections,
            List<RejectedReportRow> rejectedRows) {}

    private record DbWriteSummary(int accepted, int dbDuplicates, int alertsOpened) {}

    public record BatchIngestResult(
            int received,
            int accepted,
            int duplicates,
            int rejected,
            List<BatchRejection> rejections) {}

    public record BatchRejection(int line, String code, String detail) {}
}
