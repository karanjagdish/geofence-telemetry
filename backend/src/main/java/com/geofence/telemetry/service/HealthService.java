package com.geofence.telemetry.service;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.repository.HealthRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HealthService {

    private final HealthRepository healthRepository;

    public HealthService(HealthRepository healthRepository) {
        this.healthRepository = healthRepository;
    }

    @Transactional(readOnly = true)
    public void verifyDatabaseReady() {
        try {
            if (!healthRepository.isDatabaseReachable()) {
                throw new ApiException(
                        ProblemCode.INTERNAL_ERROR, "Database connectivity check failed");
            }
        } catch (DataAccessException ex) {
            throw new ApiException(
                    ProblemCode.INTERNAL_ERROR, "Database connectivity check failed");
        }
    }
}
