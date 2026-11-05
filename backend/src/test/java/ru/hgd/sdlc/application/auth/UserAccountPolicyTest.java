package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserAccountPolicyTest {
    private final UserAccountPolicy policy = new UserAccountPolicy();

    @Test
    void normalizesUsername() {
        assertEquals("alice", policy.normalizeUsername("AlIcE"));
        assertEquals("alice.smith", policy.normalizeUsername("AlIcE.SmItH"));
        assertEquals("alice_smith", policy.normalizeUsername("AlIcE_SmItH"));
        assertEquals("a".repeat(64), policy.normalizeUsername("a".repeat(64)));
    }

    @Test
    void commitLoginCheckDoesNotMutateOrAcceptUnsafeHistoricalNames() {
        assertTrue(policy.isValidCommitLogin("alice.smith"));
        assertTrue(policy.isValidCommitLogin("alice_smith"));
        assertTrue(policy.isValidCommitLogin("AlIcE"));
        assertFalse(policy.isValidCommitLogin("legacy-user"));
        assertFalse(policy.isValidCommitLogin("K"));
        assertFalse(policy.isValidCommitLogin(" alice"));
        assertFalse(policy.isValidCommitLogin(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {" alice", "alice ", "ali ce", "алиса", "alice-smith",
            "alice@smith", ".alice", "alice.", "alice..smith", "_alice", "alice_",
            "alice__smith", "alice._smith", "alice_.smith", "K", "aliKe"})
    void rejectsUnsafeNewUsername(String username) {
        assertThrows(ValidationException.class, () -> policy.normalizeUsername(username));
    }

    @Test
    void rejectsReservedBenchmarkUsername() {
        assertThrows(ValidationException.class,
                () -> policy.normalizeUsername("benchmark-system"));
    }

    @Test
    void rejectsUsernameLongerThan64Characters() {
        String oversized = "a".repeat(65);

        ValidationException error = assertThrows(
                ValidationException.class,
                () -> policy.normalizeUsername(oversized)
        );

        assertEquals("Username must not exceed 64 characters", error.getMessage());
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

    @Test
    void acceptsDisplayNameAtLimitAndRejectsOverflow() {
        assertEquals("a".repeat(255), policy.normalizeDisplayName("a".repeat(255)));

        ValidationException error = assertThrows(ValidationException.class,
                () -> policy.normalizeDisplayName("a".repeat(256)));
        assertEquals("max_length", error.getViolations().get(0).code());
        assertEquals("/display_name", error.getViolations().get(0).path());
        assertEquals(255, error.getViolations().get(0).params().get("max"));
    }

    @Test
    void rejectsDisplayNameWithNullCharacter() {
        ValidationException error = assertThrows(ValidationException.class,
                () -> policy.normalizeDisplayName("ok\u0000bad"));
        assertEquals("invalid_text", error.getViolations().get(0).code());
    }
}
