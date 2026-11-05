package ru.hgd.sdlc.application.shared.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageConstraintsTest {

    @ParameterizedTest
    @CsvSource({
            "1024, 1024, true",
            "1024, 1025, false",
    })
    void maxLengthBoundaryAcceptsLimitAndRejectsOverflow(int max, int length, boolean accepted) {
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.maxLengthBody(collector, "/flow_yaml/description", "description", "a".repeat(length), max);

        assertEquals(accepted, collector.isEmpty());
        if (!accepted) {
            ValidationViolation violation = collector.violations().get(0);
            assertEquals(ViolationCodes.MAX_LENGTH, violation.code());
            assertEquals("/flow_yaml/description", violation.path());
            assertEquals(1024, violation.params().get("max"));
            assertEquals("characters", violation.params().get("unit"));
            assertEquals("description must be at most 1024 characters", violation.message());
        }
    }

    @Test
    void maxLengthUsesUtf16UnitsLikeJavaScript() {
        // One astral emoji = 2 UTF-16 code units, 4 UTF-8 bytes.
        String value = "😀";
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.maxLengthBody(collector, "/title", "title", value, 2);
        assertTrue(collector.isEmpty(), "2 UTF-16 units must pass a limit of 2");

        StorageConstraints.maxLengthBody(collector, "/title", "title", value, 1);
        assertFalse(collector.isEmpty());
    }

    @Test
    void nullCharacterIsRejectedWithoutEchoingValue() {
        String secretWithNull = "token-part1\u0000token-part2";
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.noNullCharacterBody(collector, "/description", "description", secretWithNull);

        ValidationViolation violation = collector.violations().get(0);
        assertEquals(ViolationCodes.INVALID_TEXT, violation.code());
        assertFalse(violation.message().contains("token"), "message must not echo the rejected value");
    }

    @Test
    void nullValueSkipsLengthChecks() {
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.maxLengthBody(collector, "/name", "name", null, 1);
        StorageConstraints.noNullCharacterBody(collector, "/name", "name", null);
        assertTrue(collector.isEmpty());
    }

    @Test
    void jsonPointerEscapesTildeAndSlash() {
        assertEquals("/repositories/1/repo_url", StorageConstraints.pointer("repositories", "1", "repo_url"));
        assertEquals("/a~0b/c~1d", StorageConstraints.pointer("a~b", "c/d"));
    }

    @Test
    void collectorKeepsInsertionOrderAndThrowsStructuredException() {
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.maxLengthBody(collector, "/b", "b", "x".repeat(3), 2);
        StorageConstraints.maxLengthBody(collector, "/a", "a", "y".repeat(3), 2);

        ValidationException ex = assertThrows(ValidationException.class, collector::throwIfAny);
        assertEquals(2, ex.getViolations().size());
        assertEquals("/b", ex.getViolations().get(0).path(), "input order must be preserved");
        assertEquals("/a", ex.getViolations().get(1).path());
        assertEquals("b must be at most 2 characters", ex.getMessage());
        assertFalse(ex.isViolationsTruncated());
    }

    @Test
    void collectorCapsAtLimitAndMarksTruncation() {
        ViolationCollector collector = new ViolationCollector();
        for (int i = 0; i < ViolationCollector.MAX_VIOLATIONS + 5; i++) {
            collector.add(ValidationViolation.body(ViolationCodes.INVALID_VALUE, "/" + i, "field " + i + " is invalid"));
        }
        assertEquals(ViolationCollector.MAX_VIOLATIONS, collector.violations().size());
        assertTrue(collector.isTruncated());

        ValidationException ex = assertThrows(ValidationException.class, collector::throwIfAny);
        assertTrue(ex.isViolationsTruncated());
    }

    @Test
    void violationDropsParamsOutsideAllowlist() {
        ValidationViolation violation = ValidationViolation.body(
                ViolationCodes.MAX_LENGTH, "/x", "x must be at most 3 characters",
                Map.of("max", 3, "rejectedValue", "super-secret-input"));

        assertEquals(3, violation.params().get("max"));
        assertFalse(violation.params().containsKey("rejectedValue"));
    }
}
