package com.geofence.telemetry.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofence.telemetry.validation.ReportValidator;
import com.geofence.telemetry.validation.StrictNdjsonReportValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ValidationConfig {

    @Bean
    public ReportValidator reportValidator(ObjectMapper objectMapper) {
        return new StrictNdjsonReportValidator(objectMapper);
    }
}
