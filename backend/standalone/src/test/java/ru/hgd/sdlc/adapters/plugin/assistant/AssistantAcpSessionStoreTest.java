package ru.hgd.sdlc.adapters.plugin.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationLookup;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssistantAcpSessionStoreTest {

    private static AssistantAcpSessionStore newStore() {
        return newStore(new RunActivityRegistry(), mock(AssistantConversationLookup.class));
    }

    private static AssistantAcpSessionStore newStore(RunActivityRegistry activities, AssistantConversationLookup conversations) {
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
                mock(AppLogTailService.class), mock(WorkerRegistrationSession.class), conversations, activities);
    }

    @Test
    void rechecksConversationAfterTakingWriterPermitAndReleasesItForDeletedConversation() {
        var conversation = UUID.randomUUID();
        var activity = AssistantAcpSessionStore.conversationActivityId(conversation);
        var activities = new RunActivityRegistry();
        var conversations = mock(AssistantConversationRepository.class);
        var store = newStore(activities, conversations);
        when(conversations.findById(conversation)).thenAnswer(call -> {
            assertNull(activities.tryBeginCleanup(activity));
            return Optional.empty();
        });

        try (var cleanup = activities.tryBeginCleanup(activity)) {
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> store.acquire(conversation.toString()));
        }
        assertThrows(NotFoundException.class, () -> store.acquire(conversation.toString()));
        try (var cleanup = activities.tryBeginCleanup(activity)) {
            assertNotNull(cleanup);
        }
    }

    @Test
    void largeBlockReinjectsOnlyAfterCumulativeAdvancesPastMargin() {
        String conversation = UUID.randomUUID().toString();
        AssistantAcpSessionStore store = newStore();
        String largeHash = "large-block-hash";
        int bodyChars = 4096;
        long marginChars = 130000L * 3;

        ContextDedup turn1 = store.dedupFor(conversation);
        assertFalse(turn1.shouldSkip(largeHash, bodyChars), "never seen -> inject");
        turn1.record(largeHash, bodyChars);

        ContextDedup turn2 = store.dedupFor(conversation);
        turn2.record("advance-below-margin", (int) (marginChars - 1));
        assertTrue(turn2.shouldSkip(largeHash, bodyChars),
                "cumulative - offset = margin - 1 < margin -> skip");

        ContextDedup turn3 = store.dedupFor(conversation);
        turn3.record("advance-to-margin", 1);
        assertFalse(turn3.shouldSkip(largeHash, bodyChars),
                "cumulative - offset = margin -> re-feed");

        turn3.record(largeHash, bodyChars);
        ContextDedup turn4 = store.dedupFor(conversation);
        assertTrue(turn4.shouldSkip(largeHash, bodyChars),
                "after re-feed the offset advanced -> skip again");
    }

    @Test
    void smallBlockBelowFloorIsSkipForever() {
        String conversation = UUID.randomUUID().toString();
        AssistantAcpSessionStore store = newStore();
        String smallHash = "small-block-hash";
        int bodyChars = 100;

        ContextDedup turn1 = store.dedupFor(conversation);
        assertFalse(turn1.shouldSkip(smallHash, bodyChars), "never seen -> inject");
        turn1.record(smallHash, bodyChars);

        ContextDedup turn2 = store.dedupFor(conversation);
        turn2.record("big-other-block", 1_000_000);
        assertTrue(turn2.shouldSkip(smallHash, bodyChars),
                "body <= floor short-circuits margin -> skip forever");
    }

    @Test
    void coldResetReinjectsEverything() {
        String conversation = UUID.randomUUID().toString();
        AssistantAcpSessionStore store = newStore();
        String largeHash = "large-block-hash";
        int bodyChars = 4096;

        ContextDedup turn1 = store.dedupFor(conversation);
        assertFalse(turn1.shouldSkip(largeHash, bodyChars));
        turn1.record(largeHash, bodyChars);

        ContextDedup turn2 = store.dedupFor(conversation);
        assertTrue(turn2.shouldSkip(largeHash, bodyChars));

        store.resetDedup(conversation);

        ContextDedup afterReset = store.dedupFor(conversation);
        assertFalse(afterReset.shouldSkip(largeHash, bodyChars),
                "reset wipes the session state -> never seen -> inject");
    }
}
