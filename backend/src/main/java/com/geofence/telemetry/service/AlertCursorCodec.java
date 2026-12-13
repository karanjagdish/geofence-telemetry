package com.geofence.telemetry.service;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;

final class AlertCursorCodec {

    private static final int MAX_ALERT_ID_LENGTH = 64;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private AlertCursorCodec() {}

    static String encode(Instant openedAt, String alertId) {
        String raw = openedAt.toString() + "|" + alertId;
        return URL_ENCODER.encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static AlertCursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            throw new ApiException(ProblemCode.VALIDATION_FAILED, "Invalid cursor");
        }
        try {
            byte[] decodedBytes = URL_DECODER.decode(cursor);
            String raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(decodedBytes))
                            .toString();
            String[] parts = raw.split("\\|", 2);
            if (parts.length != 2
                    || parts[0].isBlank()
                    || parts[1].isBlank()
                    || parts[1].length() > MAX_ALERT_ID_LENGTH) {
                throw new ApiException(ProblemCode.VALIDATION_FAILED, "Invalid cursor");
            }
            Instant openedAt = Instant.parse(parts[0]);
            return new AlertCursor(openedAt, parts[1]);
        } catch (IllegalArgumentException | CharacterCodingException | DateTimeParseException ex) {
            throw new ApiException(ProblemCode.VALIDATION_FAILED, "Invalid cursor");
        }
    }

    record AlertCursor(Instant openedAt, String alertId) {}
}
