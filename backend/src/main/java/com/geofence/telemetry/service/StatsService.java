package com.geofence.telemetry.service;

import com.geofence.telemetry.repository.StatsRepository;
import com.geofence.telemetry.repository.StatsRepository.StatsSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StatsService {

    private final StatsRepository statsRepository;

    public StatsService(StatsRepository statsRepository) {
        this.statsRepository = statsRepository;
    }

    @Transactional(readOnly = true)
    public StatsView getStats() {
        StatsSnapshot snapshot = statsRepository.fetchStats();
        return new StatsView(
                snapshot.received(),
                snapshot.accepted(),
                snapshot.duplicates(),
                snapshot.rejected(),
                snapshot.assets(),
                snapshot.openAlerts(),
                snapshot.claimedAlerts(),
                snapshot.resolvedAlerts());
    }

    public record StatsView(
            long received,
            long accepted,
            long duplicates,
            long rejected,
            long assets,
            long openAlerts,
            long claimedAlerts,
            long resolvedAlerts) {}
}
