package ru.hgd.sdlc.adapters.plugin.assistant;

import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.settings.SettingsService;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssistantAcpSessionStoreTest {

    private static AssistantAcpSessionStore newStore() {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(180);
        return new AssistantAcpSessionStore(
                mock(AcpProcessLauncher.class),
                mock(PageSkillResolver.class),
                settings,
                mock(AcpProcessManager.class),
                mock(AppLogTailService.class));
    }

    @Test
    void largeBlockReinjectsOnlyAfterCumulativeAdvancesPastMargin() {
        AssistantAcpSessionStore store = newStore();
        String largeHash = "large-block-hash";
        int bodyChars = 4096;
        long marginChars = 130000L * 3;

        ContextDedup turn1 = store.dedupFor("s");
        assertFalse(turn1.shouldSkip(largeHash, bodyChars), "never seen -> inject");
        turn1.record(largeHash, bodyChars);

        ContextDedup turn2 = store.dedupFor("s");
        turn2.record("advance-below-margin", (int) (marginChars - 1));
        assertTrue(turn2.shouldSkip(largeHash, bodyChars),
                "cumulative - offset = margin - 1 < margin -> skip");

        ContextDedup turn3 = store.dedupFor("s");
        turn3.record("advance-to-margin", 1);
        assertFalse(turn3.shouldSkip(largeHash, bodyChars),
                "cumulative - offset = margin -> re-feed");

        turn3.record(largeHash, bodyChars);
        ContextDedup turn4 = store.dedupFor("s");
        assertTrue(turn4.shouldSkip(largeHash, bodyChars),
                "after re-feed the offset advanced -> skip again");
    }

    @Test
    void smallBlockBelowFloorIsSkipForever() {
        AssistantAcpSessionStore store = newStore();
        String smallHash = "small-block-hash";
        int bodyChars = 100;

        ContextDedup turn1 = store.dedupFor("s2");
        assertFalse(turn1.shouldSkip(smallHash, bodyChars), "never seen -> inject");
        turn1.record(smallHash, bodyChars);

        ContextDedup turn2 = store.dedupFor("s2");
        turn2.record("big-other-block", 1_000_000);
        assertTrue(turn2.shouldSkip(smallHash, bodyChars),
                "body <= floor short-circuits margin -> skip forever");
    }

    @Test
    void coldResetReinjectsEverything() {
        AssistantAcpSessionStore store = newStore();
        String largeHash = "large-block-hash";
        int bodyChars = 4096;

        ContextDedup turn1 = store.dedupFor("s3");
        assertFalse(turn1.shouldSkip(largeHash, bodyChars));
        turn1.record(largeHash, bodyChars);

        ContextDedup turn2 = store.dedupFor("s3");
        assertTrue(turn2.shouldSkip(largeHash, bodyChars));

        store.resetDedup("s3");

        ContextDedup afterReset = store.dedupFor("s3");
        assertFalse(afterReset.shouldSkip(largeHash, bodyChars),
                "reset wipes the session state -> never seen -> inject");
    }
}
