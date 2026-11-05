package ru.hgd.sdlc.domain.shared.util;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

public final class InstantUuidCursor {
    private InstantUuidCursor() {
    }

    public static String encode(Instant savedAt, UUID id) {
        if (savedAt == null || id == null) {
            return null;
        }
        return savedAt.toString() + "|" + id;
    }

    /**
     * Разбирает cursor {@code <iso-timestamp>|<uuid>}. Отказы различимы для
     * клиента: битый timestamp и битый UUID — это {@code invalid_format} с
     * query-путём поля, а не общий internal_error.
     */
    public static Parsed decode(String cursor, String fieldName) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        String path = "/" + fieldName;
        String[] parts = cursor.split("\\|", 2);
        if (parts.length != 2) {
            throw formatError(fieldName, path, "expected format <timestamp>|<uuid>");
        }
        Instant savedAt;
        try {
            savedAt = Instant.parse(parts[0]);
        } catch (DateTimeParseException ex) {
            throw formatError(fieldName, path, "timestamp is not a valid ISO-8601 instant");
        }
        UUID id;
        try {
            id = UUID.fromString(parts[1]);
        } catch (IllegalArgumentException ex) {
            throw formatError(fieldName, path, "identifier is not a valid UUID");
        }
        return new Parsed(savedAt, id);
    }

    private static ValidationException formatError(String fieldName, String path, String reason) {
        return ValidationException.ofViolations(List.of(ValidationViolation.query(
                ViolationCodes.INVALID_FORMAT, path, fieldName + " has invalid format: " + reason)), false);
    }

    public record Parsed(
            Instant savedAt,
            UUID id
    ) {
    }
}
