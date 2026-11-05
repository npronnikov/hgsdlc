package ru.hgd.sdlc.domain.shared.util;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstantUuidCursorTest {

    @Test
    void roundTripEncodesAndDecodes() {
        Instant now = Instant.now();
        UUID id = UUID.randomUUID();
        InstantUuidCursor.Parsed parsed = InstantUuidCursor.decode(InstantUuidCursor.encode(now, id), "cursor");
        assertNotNull(parsed);
        assertEquals(now, parsed.savedAt());
        assertEquals(id, parsed.id());
    }

    @Test
    void blankCursorMeansNoCursor() {
        assertNull(InstantUuidCursor.decode(null, "cursor"));
        assertNull(InstantUuidCursor.decode("  ", "cursor"));
    }

    @Test
    void brokenTimestampWithValidUuidReportsTimestampFormat() {
        String cursor = "not-a-date|" + UUID.randomUUID();
        ValidationException ex = assertThrows(ValidationException.class,
                () -> InstantUuidCursor.decode(cursor, "cursor"));

        ValidationViolation violation = ex.getViolations().get(0);
        assertEquals(ViolationCodes.INVALID_FORMAT, violation.code());
        assertEquals(ValidationViolation.Location.QUERY, violation.location());
        assertEquals("/cursor", violation.path());
        assertTrue(violation.message().contains("timestamp"));
    }

    @Test
    void brokenUuidWithValidTimestampReportsUuidFormat() {
        String cursor = Instant.now() + "|not-a-uuid";
        ValidationException ex = assertThrows(ValidationException.class,
                () -> InstantUuidCursor.decode(cursor, "cursor"));

        assertTrue(ex.getViolations().get(0).message().contains("UUID"));
    }

    @Test
    void missingSeparatorReportsFormat() {
        ValidationException ex = assertThrows(ValidationException.class,
                () -> InstantUuidCursor.decode("no-separator", "cursor"));
        assertEquals(ViolationCodes.INVALID_FORMAT, ex.getViolations().get(0).code());
    }
}
