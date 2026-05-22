package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserAccountPolicyTest {
    private final UserAccountPolicy policy = new UserAccountPolicy();

    @Test
    void normalizesUsername() {
        assertEquals("owner", policy.normalizeUsername("  OwNeR  "));
    }

    @Test
    void rejectsReservedBenchmarkUsername() {
        assertThrows(ValidationException.class,
                () -> policy.normalizeUsername("benchmark-system"));
    }

    @Test
    void rejectsUsernameLongerThanDatabaseColumn() {
        String oversized = "a".repeat(129);

        ValidationException error = assertThrows(
                ValidationException.class,
                () -> policy.normalizeUsername(oversized)
        );

        assertEquals("Username must not exceed 128 characters", error.getMessage());
    }

    @Test
    void rejectsShortPassword() {
        ValidationException error = assertThrows(ValidationException.class,
                () -> policy.validatePassword("short"));
        assertEquals("Password must be at least 6 characters", error.getMessage());
    }

    @Test
    void requiresDisplayName() {
        assertThrows(ValidationException.class, () -> policy.normalizeDisplayName("  "));
        assertEquals("Owner", policy.normalizeDisplayName("  Owner  "));
    }
}
