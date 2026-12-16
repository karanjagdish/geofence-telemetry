package com.geofence.telemetry.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class JacksonConfig {

    // API convention: ISO-8601 UTC with exactly three fractional digits, e.g.
    // 2026-11-02T06:00:05.120Z (Jackson's default drops ".000" and keeps microseconds).
    private static final DateTimeFormatter API_INSTANT =
            new DateTimeFormatterBuilder().appendInstant(3).toFormatter();

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer millisecondInstantSerializer() {
        return builder ->
                builder.serializerByType(
                        Instant.class,
                        new StdSerializer<Instant>(Instant.class) {
                            @Override
                            public void serialize(
                                    Instant value, JsonGenerator gen, SerializerProvider provider)
                                    throws IOException {
                                gen.writeString(API_INSTANT.format(value));
                            }
                        });
    }
}
