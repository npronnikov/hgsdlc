package ru.hgd.sdlc.application.assistant.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Guards the assistant runtime limits against drift (#16). With the Caffeine
 * dedup TTL removed (dedup lifetime is now the session lifetime), turnTimeout is
 * the single source for the "3 minute" timeout that used to exist as two
 * independent literals. This test pins the invariants the limits must satisfy.
 */
class AssistantLimitsConsistencyTest {

    private static SettingsService settings(int turnTimeoutSeconds, int maxSessions) {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(turnTimeoutSeconds);
        when(settings.getAssistantMaxSessions()).thenReturn(maxSessions);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        return settings;
    }

    @Test
    void limitsAreDerivedFromSettingsAndInternallyConsistent() {
        AssistantLimits limits = AssistantLimits.from(settings(240, 4));

        assertEquals(Duration.ofSeconds(240), limits.turnTimeout(), "turnTimeout follows settings (was hardcoded 3 min)");
        assertEquals(4, limits.maxSessions());
        assertTrue(limits.turnTimeout().toSeconds() >= 10, "turnTimeout has a sane floor");
        assertTrue(limits.maxSessions() >= 1, "at least one session allowed");
        assertTrue(limits.maxConcurrentTurnsPerUser() >= 1, "per-user cap is positive");
        assertEquals(130000L * 3, limits.stalenessMarginChars(), "margin chars = tokens * chars/token");
    }

    @Test
    void stalenessFloorIsPositiveSoSmallBlocksDedupForever() {
        AssistantLimits limits = AssistantLimits.from(settings(180, 2));
        assertTrue(limits.stalenessLargeBlockFloor() > 0);
    }

    @Test
    void blockHashIsStableAndDistinctBySourceAndId() {
        String h1 = ContextDedup.blockHash("flow", "1", "body");
        String h2 = ContextDedup.blockHash("flow", "1", "body");
        assertEquals(h1, h2, "same source+id+body -> stable hash");
        assertEquals(32, h1.length(), "16-byte truncated SHA-256 = 32 hex chars (128-bit)");

        assertNotEquals(h1, ContextDedup.blockHash("skill", "1", "body"), "different source -> different hash");
        assertNotEquals(h1, ContextDedup.blockHash("flow", "2", "body"), "different id -> different hash");
        assertNotEquals(h1, ContextDedup.blockHash("flow", "1", "other"), "different body -> different hash");
    }

    @Test
    void blockHashHandlesNulls() {
        String withNulls = ContextDedup.blockHash(null, null, null);
        assertEquals(32, withNulls.length());
    }

    @Test
    void blockHashDoesNotCollideOnFieldBoundaries() {
        // Bare source+id+body concatenation makes these three hash the same string
        // "flow12body"; the  delimiter keeps entity boundaries unambiguous.
        assertNotEquals(
                ContextDedup.blockHash("flow", "1", "2body"),
                ContextDedup.blockHash("flow", "12", "body"),
                "(1,2body) and (12,body) must not collide"
        );
        assertNotEquals(
                ContextDedup.blockHash("flow", "12", "body"),
                ContextDedup.blockHash("flow", "12body", ""),
                "(12,body) and (12body,empty) must not collide"
        );
    }
}
