package com.geofence.telemetry.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.repository.AlertOutboxRepository;
import com.geofence.telemetry.repository.AlertOutboxRepository.OutboxEventRow;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class AlertOutboxSseService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AlertOutboxSseService.class);
    private static final int POLL_BATCH_SIZE = 500;
    private static final Duration RETENTION_WINDOW = Duration.ofHours(24);
    private static final String RESYNC_PAYLOAD = "{\"reason\":\"resync\"}";

    private final AlertOutboxRepository alertOutboxRepository;
    private final ObjectMapper objectMapper;
    private final Set<EmitterSession> activeSessions = ConcurrentHashMap.newKeySet();
    private final AtomicLong lastSeenSeq = new AtomicLong(-1L);
    private final AtomicBoolean active = new AtomicBoolean(true);

    public AlertOutboxSseService(
            AlertOutboxRepository alertOutboxRepository,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.alertOutboxRepository = alertOutboxRepository;
        this.objectMapper = objectMapper;
        Gauge.builder("sse.connections.active", activeSessions, Set::size)
                .description("Number of active SSE client connections")
                .register(meterRegistry);
        Gauge.builder("alerts.outbox.lag", this, AlertOutboxSseService::computeOutboxLag)
                .description("Sequence lag between alert_outbox latest seq and instance cursor")
                .register(meterRegistry);
    }

    public SseEmitter subscribe(String lastEventIdHeader) {
        long currentCursor = ensureCursorInitialized();
        SseEmitter emitter = new SseEmitter(0L);
        EmitterSession session = new EmitterSession(emitter, currentCursor);

        emitter.onCompletion(() -> activeSessions.remove(session));
        emitter.onTimeout(() -> closeSession(session));
        emitter.onError(ex -> closeSession(session));

        Optional<Long> requestedSeq = parsePositiveSeq(lastEventIdHeader);

        session.lock();
        try {
            if (!sendInitialComment(session)) {
                return emitter;
            }

            if (requestedSeq.isPresent()) {
                session.setLastSentSeq(requestedSeq.get());
                activeSessions.add(session);
                replayOrResyncLocked(session, requestedSeq.get());
            } else {
                activeSessions.add(session);
            }
        } finally {
            session.unlock();
        }

        return emitter;
    }

    @Scheduled(fixedDelay = 200)
    public void pollOutbox() {
        if (!active.get()) {
            return;
        }
        try {
            long currentCursor = ensureCursorInitialized();
            long latestSeq = alertOutboxRepository.findLatestSeq();

            if (latestSeq < currentCursor) {
                resetCursorAfterTruncation();
                currentCursor = 0L;
            }
            if (latestSeq == currentCursor) {
                return;
            }

            while (active.get() && currentCursor < latestSeq) {
                List<OutboxEventRow> rows =
                        alertOutboxRepository.findAfterSeq(currentCursor, POLL_BATCH_SIZE);
                if (rows.isEmpty()) {
                    break;
                }
                for (OutboxEventRow row : rows) {
                    String payloadJson = serializePayload(row);
                    broadcastEvent(row.seq(), payloadJson);
                    currentCursor = row.seq();
                }
                lastSeenSeq.set(currentCursor);
                if (rows.size() < POLL_BATCH_SIZE) {
                    break;
                }
            }
        } catch (DataAccessException ex) {
            if (active.get()) {
                log.warn("Skipping alert_outbox poll cycle: {}", ex.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 15000)
    public void sendHeartbeats() {
        if (!active.get()) {
            return;
        }
        for (EmitterSession session : activeSessions) {
            session.lock();
            try {
                if (!activeSessions.contains(session)) {
                    continue;
                }
                session.emitter().send(SseEmitter.event().comment(" heartbeat"));
            } catch (IOException | RuntimeException ex) {
                closeSession(session);
            } finally {
                session.unlock();
            }
        }
    }

    @Scheduled(fixedDelay = 3600000)
    public void pruneOldOutboxEvents() {
        if (!active.get()) {
            return;
        }
        try {
            Instant cutoff = Instant.now().minus(RETENTION_WINDOW);
            int deleted = alertOutboxRepository.deleteOlderThan(cutoff);
            if (deleted > 0) {
                log.info("Pruned expired alert_outbox events count={}", deleted);
            }
        } catch (DataAccessException ex) {
            if (active.get()) {
                log.warn("Skipping alert_outbox prune cycle: {}", ex.getMessage());
            }
        }
    }

    @Override
    public void destroy() {
        active.set(false);
        for (EmitterSession session : activeSessions) {
            closeSession(session);
        }
    }

    private long ensureCursorInitialized() {
        long current = lastSeenSeq.get();
        if (current >= 0L) {
            return current;
        }
        long latest = alertOutboxRepository.findLatestSeq();
        lastSeenSeq.compareAndSet(-1L, latest);
        return lastSeenSeq.get();
    }

    private void resetCursorAfterTruncation() {
        lastSeenSeq.set(0L);
        for (EmitterSession session : activeSessions) {
            session.lock();
            try {
                session.setLastSentSeq(0L);
            } finally {
                session.unlock();
            }
        }
    }

    private double computeOutboxLag() {
        long cursor = lastSeenSeq.get();
        if (cursor < 0L) {
            return 0.0;
        }
        try {
            long latest = alertOutboxRepository.findLatestSeq();
            return Math.max(0L, latest - cursor);
        } catch (RuntimeException ex) {
            return 0.0;
        }
    }

    private boolean sendInitialComment(EmitterSession session) {
        try {
            session.emitter().send(SseEmitter.event().comment(" connected"));
            return true;
        } catch (IOException | RuntimeException ex) {
            closeSession(session);
            return false;
        }
    }

    private void replayOrResyncLocked(EmitterSession session, long requestedSeq) {
        Optional<Long> oldestSeq = alertOutboxRepository.findOldestSeq();
        List<OutboxEventRow> missed =
                alertOutboxRepository.findAfterSeq(requestedSeq, POLL_BATCH_SIZE + 1);

        boolean prunedGap = oldestSeq.isPresent() && oldestSeq.get() > requestedSeq;
        boolean tooFarBehind = missed.size() > POLL_BATCH_SIZE;

        if (prunedGap || tooFarBehind) {
            long latestSeq = alertOutboxRepository.findLatestSeq();
            SseEmitter.SseEventBuilder event =
                    SseEmitter.event().name("resync").data(RESYNC_PAYLOAD);
            if (latestSeq > 0L) {
                event.id(Long.toString(latestSeq));
            }
            try {
                session.emitter().send(event);
                session.setLastSentSeq(Math.max(requestedSeq, latestSeq));
            } catch (IOException | RuntimeException ex) {
                closeSession(session);
            }
            return;
        }

        for (OutboxEventRow row : missed) {
            if (!sendAlertEventLocked(session, row.seq(), serializePayload(row))) {
                return;
            }
        }
    }

    private void broadcastEvent(long seq, String payloadJson) {
        for (EmitterSession session : activeSessions) {
            session.lock();
            try {
                if (!activeSessions.contains(session)) {
                    continue;
                }
                sendAlertEventLocked(session, seq, payloadJson);
            } finally {
                session.unlock();
            }
        }
    }

    private boolean sendAlertEventLocked(EmitterSession session, long seq, String payloadJson) {
        if (seq <= session.lastSentSeq()) {
            return true;
        }
        try {
            session.emitter()
                    .send(
                            SseEmitter.event()
                                    .id(Long.toString(seq))
                                    .name("alert")
                                    .data(payloadJson));
            session.setLastSentSeq(seq);
            return true;
        } catch (IOException | RuntimeException ex) {
            closeSession(session);
            return false;
        }
    }

    private void closeSession(EmitterSession session) {
        activeSessions.remove(session);
        try {
            session.emitter().complete();
        } catch (RuntimeException ignored) {
            // Emitter already completed or closed.
        }
    }

    private String serializePayload(OutboxEventRow row) {
        try {
            return objectMapper.writeValueAsString(
                    new AlertOutboxEventPayload(
                            row.seq(), row.alertId(), row.eventType(), row.createdAt()));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize alert outbox payload", ex);
        }
    }

    private static Optional<Long> parsePositiveSeq(String rawHeader) {
        if (rawHeader == null || rawHeader.isBlank()) {
            return Optional.empty();
        }
        try {
            long parsed = Long.parseLong(rawHeader.trim());
            return parsed > 0L ? Optional.of(parsed) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private record AlertOutboxEventPayload(
            long seq, String alertId, String eventType, Instant createdAt) {}

    private static final class EmitterSession {

        private final SseEmitter emitter;
        private final ReentrantLock lock = new ReentrantLock();
        private long lastSentSeq;

        private EmitterSession(SseEmitter emitter, long lastSentSeq) {
            this.emitter = emitter;
            this.lastSentSeq = lastSentSeq;
        }

        private SseEmitter emitter() {
            return emitter;
        }

        private void lock() {
            lock.lock();
        }

        private void unlock() {
            lock.unlock();
        }

        private long lastSentSeq() {
            return lastSentSeq;
        }

        private void setLastSentSeq(long lastSentSeq) {
            this.lastSentSeq = lastSentSeq;
        }
    }
}
