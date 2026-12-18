package ru.hgd.sdlc.adapters.plugin.assistant;

import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;

import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.worker;
import static ru.hgd.sdlc.adapters.plugin.assistant.AssistantOwnedSessionTestFixture.conversations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression coverage for the session-lifecycle surfaces fixed in ranks #1/#2/#3:
 * getOrCreate reuse (no double-spawn), turn-aware LRU eviction, evict-on-delete,
 * @PreDestroy shutdown, the ACP_ASSISTANT_BUSY refusal, and the per-user
 * concurrent-turn cap. Overrides the package-visible {@code createSession} seam so no
 * real OS process is spawned.
 */
class AssistantAcpSessionStoreLifecycleTest {
    private static final String A = "00000000-0000-0000-0000-000000000001";
    private static final String B = "00000000-0000-0000-0000-000000000002";
    private static final String C = "00000000-0000-0000-0000-000000000003";

    @TempDir
    Path tempDir;

    private final AtomicInteger sessionIdSeq = new AtomicInteger();

    @FunctionalInterface
    interface SpawnFn {
        AssistantAcpSessionStore.RawSession create(String key) throws Exception;
    }

    private AssistantAcpSessionStore newStore(int maxSessions, SpawnFn spawn) {
        return newStore(maxSessions, mock(AcpProcessManager.class), spawn);
    }

    private AssistantAcpSessionStore newStore(
            int maxSessions, AcpProcessManager processManager, SpawnFn spawn
    ) {
        return newStore(maxSessions, processManager, mock(AcpProcessLauncher.class), spawn);
    }

    private AssistantAcpSessionStore newStore(
            int maxSessions, AcpProcessManager processManager, AcpProcessLauncher launcher, SpawnFn spawn
    ) {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(maxSessions);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(180);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(64);
        when(processManager.liveCount()).thenReturn(0);
        return new AssistantAcpSessionStore(
                launcher,
                mock(PageSkillResolver.class),
                settings,
                processManager,
                mock(AppLogTailService.class), worker(tempDir), conversations(), new RunActivityRegistry()) {
            @Override
            RawSession createSession(String key) throws Exception {
                return spawn.create(key);
            }
        };
    }

    private AssistantAcpSessionStore.RawSession raw(AcpClientSideConnection connection) throws Exception {
        return raw(connection, null);
    }

    private AssistantAcpSessionStore.RawSession raw(AcpClientSideConnection connection, Process process) throws Exception {
        return raw(connection, process, null);
    }

    private AssistantAcpSessionStore.RawSession raw(
            AcpClientSideConnection connection, Process process,
            AcpClientSideConnection.SessionModelState models
    ) throws Exception {
        Path ws = Files.createDirectory(tempDir.resolve("ws-" + sessionIdSeq.incrementAndGet()));
        return new AssistantAcpSessionStore.RawSession(
                connection, "sid-" + sessionIdSeq.get(), models, ws, process);
    }

    private static AcpClientSideConnection connection(boolean alive, boolean activeTurn) {
        AcpClientSideConnection c = mock(AcpClientSideConnection.class);
        when(c.isAlive()).thenReturn(alive);
        when(c.hasActiveTurn()).thenReturn(activeTurn);
        return c;
    }

    @Test
    void reusesLiveSessionAndDoesNotDoubleSpawn() throws Exception {
        AtomicInteger spawns = new AtomicInteger();
        AcpClientSideConnection conn = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, key -> {
            spawns.incrementAndGet();
            return raw(conn);
        });

        TurnContext first = store.acquire(A);
        assertTrue(first.freshlyCreated(), "first acquire creates the session");

        TurnContext second = store.acquire(A);
        assertFalse(second.freshlyCreated(), "second acquire reuses the live session");
        assertEquals(1, spawns.get(), "the OS process is spawned exactly once for the key");
    }

    @Test
    void eachTurnClosesItsSessionAndReleasesCapacityEvenBeforePrompt() throws Exception {
        var manager = mock(AcpProcessManager.class);
        var first = connection(true, false);
        var second = connection(true, false);
        AtomicInteger spawns = new AtomicInteger();
        var store = newStore(2, manager, key -> raw(spawns.getAndIncrement() == 0 ? first : second));

        assertThrows(IllegalStateException.class, () -> {
            try (var turn = store.openTurn(A)) {
                assertTrue(store.acquire(A).freshlyCreated());
                throw new IllegalStateException("preparation failed");
            }
        });
        assertFalse(store.hasSessionForTest(A));
        verify(first).close();
        verify(manager).releaseAssistantSlot(any());
        try (var turn = store.openTurn(A)) {
            assertTrue(store.acquire(A).freshlyCreated());
        }
        assertFalse(store.hasSessionForTest(A));
        assertEquals(2, spawns.get());
        verify(second).close();
        verify(manager, times(2)).releaseAssistantSlot(any());
    }

    @Test
    void aPreparingTurnCannotBeEvictedToMakeRoomForAnotherConversation() throws Exception {
        var first = connection(true, false);
        var store = newStore(1, key -> raw(key.equals(A) ? first : connection(true, false)));
        try (var turn = store.openTurn(A)) {
            assertTrue(store.acquire(A).freshlyCreated());
            store.pinLastUsedMillisForTest(A, 0);
            store.sweepIdleAssistantSessions();
            try (var competing = store.openTurn(B)) {
                var failure = assertThrows(AcpRuntimeException.class, () -> store.acquire(B));
                assertEquals("ACP_ASSISTANT_BUSY", failure.getErrorCode());
            }
            assertTrue(store.hasSessionForTest(A));
            verify(first, never()).close();
        }
        assertFalse(store.hasSessionForTest(A));
        verify(first).close();
        try (var turn = store.openTurn(B)) {
            assertTrue(store.acquire(B).freshlyCreated());
        }
    }

    @Test
    void evictsOldestIdleWhenCapReached() throws Exception {
        AcpClientSideConnection connA = connection(true, false);
        AcpClientSideConnection connB = connection(true, false);
        AcpClientSideConnection connC = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, key -> raw(switch (key) {
            case A -> connA;
            case B -> connB;
            case C -> connC;
            default -> connection(true, false);
        }));

        store.acquire(A);
        store.pinLastUsedMillisForTest(A, 1000L);
        store.acquire(B);
        store.pinLastUsedMillisForTest(B, 2000L);

        store.acquire(C); // cap is 2 -> oldest idle (a) must be evicted

        assertFalse(store.hasSessionForTest(A), "oldest session evicted");
        assertTrue(store.hasSessionForTest(B));
        assertTrue(store.hasSessionForTest(C));
        verify(connA).close();
    }

    @Test
    void busyWhenAllSessionsHaveActiveTurn() throws Exception {
        AcpClientSideConnection connA = connection(true, true);
        AcpClientSideConnection connB = connection(true, true);
        AssistantAcpSessionStore store = newStore(2, key -> raw(switch (key) {
            case A -> connA;
            case B -> connB;
            default -> connection(true, false);
        }));

        store.acquire(A);
        store.acquire(B);

        AcpRuntimeException ex = assertThrows(AcpRuntimeException.class, () -> store.acquire(C));
        assertEquals("ACP_ASSISTANT_BUSY", ex.getErrorCode(), "refuse instead of killing an in-flight stream");
    }

    @Test
    void evictOnDeleteConversationClosesAndClears() throws Exception {
        AcpClientSideConnection conn = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, key -> raw(conn));

        store.acquire(A);
        assertTrue(store.hasSessionForTest(A));

        store.evict(A);

        assertFalse(store.hasSessionForTest(A));
        verify(conn).close();
        // dedup state is dropped together with the session
        assertFalse(store.dedupFor(A).seen("anything"));
    }

    @Test
    void preDestroyShutdownClosesAllSessions() throws Exception {
        AcpClientSideConnection connA = connection(true, false);
        AcpClientSideConnection connB = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, key -> raw(A.equals(key) ? connA : connB));

        store.acquire(A);
        store.acquire(B);

        store.shutdown();

        assertFalse(store.hasSessionForTest(A));
        assertFalse(store.hasSessionForTest(B));
        verify(connA).close();
        verify(connB).close();
    }

    @Test
    void perUserConcurrentTurnCapIsOne() {
        AssistantAcpSessionStore store = newStore(2, key -> raw(connection(true, false)));

        assertTrue(store.tryAcquireUserTurn("user-1"), "first turn for user is allowed");
        assertFalse(store.tryAcquireUserTurn("user-1"), "second concurrent turn for same user is refused");
        store.releaseUserTurn("user-1");
        assertTrue(store.tryAcquireUserTurn("user-1"), "after release a new turn is allowed");

        // independent users are not blocked by each other
        assertTrue(store.tryAcquireUserTurn("user-2"));
    }

    @Test
    void freshlyCreatedReportsColdEvenAfterDeadSessionReplacement() throws Exception {
        AcpClientSideConnection dead = connection(false, false);
        AcpClientSideConnection alive = connection(true, false);
        AtomicInteger spawns = new AtomicInteger();
        AssistantAcpSessionStore store = newStore(2, key -> {
            spawns.incrementAndGet();
            return raw(spawns.get() == 1 ? dead : alive);
        });

        TurnContext first = store.acquire(A);
        assertTrue(first.freshlyCreated());

        // The dead session is replaced on the next acquire -> freshlyCreated again
        TurnContext second = store.acquire(A);
        assertTrue(second.freshlyCreated(), "a dead session is treated as cold (re-created)");
        verify(dead).close();
    }

    @Test
    void spawnAndEvictAccountForAssistantLiveCount() throws Exception {
        AcpProcessManager pm = mock(AcpProcessManager.class);
        when(pm.liveCount()).thenReturn(0);
        Process process = mock(Process.class);
        AssistantAcpSessionStore store = newStore(2, pm, key -> raw(connection(true, false), process));

        store.acquire(A);
        verify(pm).acquireAssistantSlot(org.mockito.ArgumentMatchers.any());

        store.evict(A);
        verify(pm).releaseAssistantSlot(org.mockito.ArgumentMatchers.any());
        verify(pm).destroyProcessTree(process);
    }

    @Test
    void closeQuietKillsProcessTreeBeforeClosingConnection() throws Exception {
        // Regression: destroyProcessTree snapshots descendants() of the LIVE bash parent. If
        // connection.close() ran first it could terminate bash, emptying the tree so the agent child
        // (claude/qwen/codex) escapes the kill — reparented to pid 1 with env creds — and deleteQuiet
        // would then wipe files from under the live orphan. Verify kill precedes close.
        AcpProcessManager pm = mock(AcpProcessManager.class);
        when(pm.liveCount()).thenReturn(0);
        Process process = mock(Process.class);
        AcpClientSideConnection conn = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, pm, key -> raw(conn, process));

        store.acquire(A);
        store.evict(A);

        InOrder order = inOrder(pm, conn);
        order.verify(pm).destroyProcessTree(process);
        order.verify(conn).close();
        verify(pm).releaseAssistantSlot(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unconfirmedManagedEvictionRetainsAssistantWorkspaceAndSlot() throws Exception {
        AcpProcessManager manager = mock(AcpProcessManager.class);
        Process process = mock(Process.class);
        var connection = connection(true, false);
        var worker = mock(WorkerRunProcesses.class);
        when(worker.manages(process)).thenReturn(true);
        org.mockito.Mockito.doThrow(new java.io.IOException("no exit proof"))
                .when(worker).stopAndConfirm(eq(process), any());
        var launcher = new AcpProcessLauncher(mock(AcpProcessSettings.class), new com.fasterxml.jackson.databind.ObjectMapper(), worker);
        var session = raw(connection, process);
        var store = newStore(2, manager, launcher, key -> session);

        store.acquire(A);
        store.evict(A);

        verify(worker).stopAndConfirm(eq(process), any());
        verify(manager, never()).releaseAssistantSlot(any());
        assertTrue(java.nio.file.Files.isDirectory(session.workspace()));
    }

    @Test
    void deadSessionRespawnClearsDedupState() throws Exception {
        // Regression: createOrGetSlow's dead branch must clear dedup in place. Without it the new
        // wrap()->dedupStateFor(key) re-adopts the STALE offsets; on a cold respawn (includeHistory=true)
        // every page_data block is seen()->skipped and skipped blocks never record(), so page_data is
        // silently absent for the rest of the conversation.
        AtomicInteger spawns = new AtomicInteger();
        AcpClientSideConnection conn1 = connection(true, false);
        AcpClientSideConnection conn2 = connection(true, false);
        AssistantAcpSessionStore store = newStore(2, key -> {
            spawns.incrementAndGet();
            return raw(spawns.get() == 1 ? conn1 : conn2);
        });

        store.acquire(A).dedup().record("page-data-hash", 4096);
        assertTrue(store.dedupFor(A).seen("page-data-hash"),
                "block recorded into the session's shared dedup state");

        when(conn1.isAlive()).thenReturn(false); // session dies

        TurnContext respawned = store.acquire(A);
        assertTrue(respawned.freshlyCreated(), "dead session is cold-replaced");
        assertFalse(respawned.dedup().seen("page-data-hash"),
                "respawn cleared dedup in place -> page_data block is re-fed, not seen as stale");
        assertFalse(store.dedupFor(A).seen("page-data-hash"),
                "dedupFor() agrees (single source of truth)");
    }

    @Test
    void refusesWhenSharedAcpLiveCapacitySaturated() throws Exception {
        AcpProcessManager pm = mock(AcpProcessManager.class);
        org.mockito.Mockito.doThrow(new ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException("full", java.util.Map.of()))
                .when(pm).acquireAssistantSlot(org.mockito.ArgumentMatchers.any());
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(180);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(4);
        AssistantAcpSessionStore store = new AssistantAcpSessionStore(
                mock(AcpProcessLauncher.class),
                mock(PageSkillResolver.class),
                settings,
                pm,
                mock(AppLogTailService.class), worker(tempDir), conversations(), new RunActivityRegistry()) {
            @Override
            RawSession createSession(String key) throws Exception {
                return raw(connection(true, false));
            }
        };

        AcpRuntimeException ex = assertThrows(AcpRuntimeException.class, () -> store.acquire(A));
        assertEquals("ACP_ASSISTANT_BUSY", ex.getErrorCode(), "shared acp_max_live_processes gate refuses spawn");
        verify(pm).acquireAssistantSlot(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void resetDedupKeepsAcquireAndDedupForConsistentOnWarmSession() throws Exception {
        AssistantAcpSessionStore store = newStore(2, key -> raw(connection(true, false)));

        store.acquire(A);
        store.dedupFor(A).record("hash-1", 100);
        assertTrue(store.acquire(A).dedup().seen("hash-1"));

        store.resetDedup(A);

        assertFalse(store.acquire(A).dedup().seen("hash-1"),
                "resetDedup clears the state the warm session observes via acquire()");
        assertFalse(store.dedupFor(A).seen("hash-1"),
                "and the map-based dedupFor() agrees (single source of truth)");
    }

    @Test
    void concurrentAcquireColdKeySpawnsExactlyOnce() throws Exception {
        int threads = 8;
        AtomicInteger creates = new AtomicInteger();
        AssistantAcpSessionStore store = newStore(threads, key -> {
            creates.incrementAndGet();
            return raw(connection(true, false));
        });
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                store.acquire(A);
                return null;
            }));
        }
        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, creates.get(), "concurrent cold acquire spawns the OS process exactly once");
    }

    @Test
    void chatModelsReportsSpawnModelsAndEmptyBeforeSession() throws Exception {
        AcpClientSideConnection conn = connection(true, false);
        AcpClientSideConnection.SessionModelState models = new AcpClientSideConnection.SessionModelState(
                List.of(new AcpClientSideConnection.ModelInfo("qwen-max", "Qwen Max", null)), "qwen-max");
        AssistantAcpSessionStore store = newStore(2, key -> raw(conn, null, models));

        assertTrue(store.chatModels(A).availableModels().isEmpty(),
                "no live session yet -> empty list (the selector shows its hint)");

        store.acquire(A);
        AssistantChatModels reported = store.chatModels(A);
        assertEquals(1, reported.availableModels().size());
        assertEquals("qwen-max", reported.availableModels().get(0).modelId());
        assertEquals("Qwen Max", reported.availableModels().get(0).name());
        assertEquals("qwen-max", reported.currentModelId());
    }

    @Test
    void askAppliesRequestedModelBeforePromptAndSkipsUnknownOrRepeated() throws Exception {
        AcpClientSideConnection conn = connection(true, false);
        when(conn.prompt(any(), any(), any(), any(), any()))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", ""));
        AcpClientSideConnection.SessionModelState models = new AcpClientSideConnection.SessionModelState(
                List.of(new AcpClientSideConnection.ModelInfo("qwen-max", null, null),
                        new AcpClientSideConnection.ModelInfo("qwen-plus", null, null)),
                "qwen-max");
        AssistantAcpSessionStore store = newStore(2, key -> raw(conn, null, models));
        store.acquire(A);

        store.askStreaming(A, "hello", "qwen-plus", () -> AcpTurnPolicy.ASK_AGENT);
        InOrder order = inOrder(conn);
        order.verify(conn).setModel(eq("sid-1"), eq("qwen-plus"), any());
        order.verify(conn).prompt(eq("sid-1"), any(), any(), any(), any());
        assertEquals("qwen-plus", store.chatModels(A).currentModelId(),
                "chatModels reflects the applied selection");

        // Same model again -> no redundant set_model.
        store.askStreaming(A, "again", "qwen-plus", () -> AcpTurnPolicy.ASK_AGENT);
        // Unknown model -> skipped, the turn still runs on the current model.
        store.askStreaming(A, "third", "gpt-unknown", () -> AcpTurnPolicy.ASK_AGENT);
        verify(conn, times(1)).setModel(any(), any(), any());
    }

    @Test
    void userTurnCounterIsReclaimedWhenItReturnsToZero() {
        AssistantAcpSessionStore store = newStore(2, key -> raw(connection(true, false)));

        store.tryAcquireUserTurn("lonely");
        store.releaseUserTurn("lonely");

        // A new acquire for the same user must succeed and not be blocked by a
        // stale counter stuck at 1 — and a second acquire is refused (cap = 1),
        // proving the counter is live (not leaked at its old value).
        assertTrue(store.tryAcquireUserTurn("lonely"));
        assertFalse(store.tryAcquireUserTurn("lonely"));
        store.releaseUserTurn("lonely");
    }
}
