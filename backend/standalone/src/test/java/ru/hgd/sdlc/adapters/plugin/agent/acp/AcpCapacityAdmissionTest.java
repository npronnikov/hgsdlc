package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.domain.execution.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Timeout(15)
class AcpCapacityAdmissionTest {
    @TempDir Path root;
    final AtomicReference<AcpCapacityLimits> limits = new AtomicReference<>(new AcpCapacityLimits(4, 2, 1));
    final AcpProcessSettings settings = mock(AcpProcessSettings.class);
    final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    final Map<UUID, RunEntity> records = new ConcurrentHashMap<>();
    final Map<Process, AtomicBoolean> alive = new ConcurrentHashMap<>();

    AcpProcessManager manager() {
        when(settings.getAcpCapacityLimits()).thenAnswer(call -> limits.get());
        when(runs.findById(any())).thenAnswer(call -> Optional.ofNullable(records.get(call.getArgument(0))));
        when(paths.resolveRunRoot(any(), any())).thenAnswer(call -> root.resolve(call.getArgument(1, UUID.class).toString()));
        when(launcher.startRun(anyString(), any(Path.class), any(UUID.class), nullable(Path.class)))
                .thenAnswer(call -> {
                    Process process = mock(Process.class);
                    AtomicBoolean state = new AtomicBoolean(true);
                    alive.put(process, state);
                    when(process.isAlive()).thenAnswer(ignored -> state.get());
                    when(process.pid()).thenReturn(123L);
                    return new AcpProcessLauncher.StartedAcpProcess("test", process, mock(AcpClientSideConnection.class));
                });
        doAnswer(call -> {
            AcpProcessLauncher.StartedAcpProcess process = call.getArgument(0);
            if (process != null) alive.get(process.process()).set(false);
            return null;
        }).when(launcher).stop(any());
        return new AcpProcessManager(settings, paths, new WorkerRunProcessStateService(runs), new ObjectMapper(), eventPublisher, launcher);
    }

    RunEntity run(boolean benchmark) {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING)
                .launchSource(benchmark ? RunLaunchSource.BENCHMARK : RunLaunchSource.RUN_CONSOLE).build();
        records.put(run.getId(), run);
        return run;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void admissionRechecksClearedWorkspaceAfterEnteringWriter(boolean deleted) {
        var manager = manager();
        var stale = run(false);
        UUID id = stale.getId();
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        when(launcher.enterWriter(id)).thenAnswer(call -> {
            if (deleted) records.remove(id);
            else records.put(id, RunEntity.builder().id(id).status(RunStatus.COMPLETED).clearedAt(Instant.now()).build());
            return null;
        });

        var error = assertThrows(AcpRuntimeException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(stale), "qwen"));

        assertEquals("ACP_SESSION_MISSING", error.getErrorCode());
        verifyNoInteractions(paths);
        assertEquals(0, manager.liveCount());
    }

    @Test
    void judgeRetainsReservationAcrossInternalProcessRestartUntilWorkerFinishes() {
        AcpProcessManager manager = manager();
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        UUID judge = UUID.randomUUID();
        manager.setBenchmarkJudgePending(true);
        assertTrue(manager.reserveBenchmarkSlot(judge));
        RunEntity judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        var first = manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");
        manager.stop(judge, "ACP prompt timeout");
        assertFalse(first.process().isAlive());
        assertEquals(1, manager.liveCount());
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        var restarted = manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");
        assertTrue(restarted.process().isAlive());
        assertEquals(1, manager.liveCount());
        alive.get(restarted.process()).set(false); // Unexpected process death also keeps the worker's reservation.
        assertEquals(1, manager.liveCount());
        var afterDeath = manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");
        assertTrue(afterDeath.process().isAlive());
        manager.releaseBenchmarkSlot(judge);
        assertFalse(afterDeath.process().isAlive());
        assertEquals(0, manager.liveCount());
    }

    @Test
    void taskExitCallbackRetainsJudgeCapacityUntilFinalRelease() {
        AcpProcessManager manager = manager();
        UUID judge = UUID.randomUUID();
        var afterExit = new AtomicReference<Runnable>();
        doAnswer(call -> {
            afterExit.set(call.getArgument(1, Runnable.class));
            return null;
        }).when(launcher).afterTaskExit(any(Process.class), any(Runnable.class));
        assertTrue(manager.reserveBenchmarkSlot(judge));
        var judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        var process = manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");

        assertNotNull(afterExit.get());
        afterExit.get().run();

        assertFalse(process.process().isAlive());
        assertEquals(1, manager.liveCount());
        assertEquals(1, manager.benchmarkLiveCount());
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        verifyNoInteractions(eventPublisher);

        manager.releaseBenchmarkSlot(judge);
        manager.releaseBenchmarkSlot(judge);

        assertEquals(0, manager.liveCount());
        assertEquals(0, manager.benchmarkLiveCount());
        verify(eventPublisher).publishEvent(any(AcpSlotFreedEvent.class));
    }

    @Test
    void ticketWithoutRegisteredProcessRetainsJudgeCapacityUntilLaterConfirmation() {
        AcpProcessManager manager = manager();
        UUID judge = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        var activities = new RunActivityRegistry();
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        when(launcher.tryBeginCleanupWithProcessRecovery(judge))
                .thenAnswer(call -> activities.tryBeginCleanupWithProcessRecovery(judge));
        when(launcher.confirmCleanupProcesses(judge)).thenAnswer(call -> {
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> activities.enterWriter(judge));
            return !activities.hasUnconfirmedProcesses(judge);
        });
        when(launcher.hasUnconfirmedProcesses(any(UUID.class)))
                .thenAnswer(call -> activities.hasUnconfirmedProcesses(call.getArgument(0, UUID.class)));
        when(launcher.startRun(anyString(), any(Path.class), eq(judge), nullable(Path.class)))
                .thenAnswer(call -> {
                    activities.holdForUnconfirmedProcess(judge, ticket);
                    throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Unconfirmed launch");
                });
        assertTrue(manager.reserveBenchmarkSlot(judge));
        var judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        assertThrows(AcpRuntimeException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test"));

        assertThrows(RunWorkerUnavailableException.class, () -> manager.releaseBenchmarkSlot(judge));
        manager.retryPendingBenchmarkReleases();

        assertEquals(1, manager.liveCount());
        assertEquals(1, manager.benchmarkLiveCount());
        assertTrue(activities.hasUnconfirmedProcesses(judge));
        assertFalse(manager.reserveBenchmarkSlot(judge));
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        verifyNoInteractions(eventPublisher);

        activities.confirmProcessExit(judge, ticket);
        manager.retryPendingBenchmarkReleases();
        manager.retryPendingBenchmarkReleases();
        manager.releaseBenchmarkSlot(judge);

        assertEquals(0, manager.liveCount());
        assertEquals(0, manager.benchmarkLiveCount());
        verify(eventPublisher).publishEvent(any(AcpSlotFreedEvent.class));
        assertTrue(manager.reserveBenchmarkSlot(UUID.randomUUID()));
    }

    @Test
    void managedPendingReleaseWaitsForOriginalWriterAndRecoversUnderCleanupPermit() {
        AcpProcessManager manager = manager();
        UUID judge = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        var activities = new RunActivityRegistry();
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        when(launcher.hasUnconfirmedProcesses(judge)).thenAnswer(call -> activities.hasUnconfirmedProcesses(judge));
        when(launcher.tryBeginCleanupWithProcessRecovery(judge))
                .thenAnswer(call -> activities.tryBeginCleanupWithProcessRecovery(judge));
        when(launcher.startRun(anyString(), any(Path.class), eq(judge), nullable(Path.class)))
                .thenAnswer(call -> {
                    activities.holdForUnconfirmedProcess(judge, ticket);
                    throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Unconfirmed launch");
                });
        when(launcher.confirmCleanupProcesses(judge)).thenAnswer(call -> {
            assertEquals(1, manager.benchmarkLiveCount());
            activities.confirmProcessExit(judge, ticket);
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> activities.enterWriter(judge));
            return true;
        });
        var judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        try (var writer = activities.enterWriter(judge)) {
            assertTrue(manager.reserveBenchmarkSlot(judge));
            assertThrows(AcpRuntimeException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test"));
            assertThrows(RunWorkerUnavailableException.class, () -> manager.releaseBenchmarkSlot(judge));

            manager.retryPendingBenchmarkReleases();

            assertEquals(1, manager.liveCount());
            assertEquals(1, manager.benchmarkLiveCount());
            assertTrue(activities.hasUnconfirmedProcesses(judge));
            verify(launcher).tryBeginCleanupWithProcessRecovery(judge);
            verify(launcher, never()).confirmCleanupProcesses(judge);
            verifyNoInteractions(eventPublisher);
        }

        manager.retryPendingBenchmarkReleases();

        assertFalse(activities.hasUnconfirmedProcesses(judge));
        assertEquals(0, manager.liveCount());
        assertEquals(0, manager.benchmarkLiveCount());
        verify(launcher).confirmCleanupProcesses(judge);
        verify(eventPublisher).publishEvent(any(AcpSlotFreedEvent.class));
        try (var cleanup = activities.tryBeginCleanup(judge)) {
            assertNotNull(cleanup, "Recovery must release its cleanup permit");
        }
    }

    @Test
    void failedJudgeStopRetainsCapacityUntilPendingReleaseRetriesSuccessfully() {
        AcpProcessManager manager = manager();
        UUID judge = UUID.randomUUID();
        var activities = new RunActivityRegistry();
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        when(launcher.tryBeginCleanupWithProcessRecovery(judge))
                .thenAnswer(call -> activities.tryBeginCleanupWithProcessRecovery(judge));
        when(launcher.confirmCleanupProcesses(judge)).thenReturn(true);
        assertTrue(manager.reserveBenchmarkSlot(judge));
        var judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        var process = manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");
        when(launcher.hasManagedGroup(process.process())).thenReturn(true);
        var stopFailure = new IllegalStateException("Supervisor exit confirmation failed");
        doThrow(stopFailure).doAnswer(call -> {
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> activities.enterWriter(judge));
            alive.get(process.process()).set(false);
            return null;
        }).when(launcher).stop(any(AcpProcessLauncher.StartedAcpProcess.class));

        try (var writer = activities.enterWriter(judge)) {
            assertSame(stopFailure, assertThrows(IllegalStateException.class, () -> manager.releaseBenchmarkSlot(judge)));
            manager.retryPendingBenchmarkReleases();

            assertTrue(process.process().isAlive());
            assertEquals(1, manager.liveCount());
            assertEquals(1, manager.benchmarkLiveCount());
            assertFalse(manager.reserveBenchmarkSlot(judge));
            assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
            verify(launcher).stop(any(AcpProcessLauncher.StartedAcpProcess.class));
            verifyNoInteractions(eventPublisher);
        }

        manager.retryPendingBenchmarkReleases();

        assertFalse(process.process().isAlive());
        assertEquals(0, manager.liveCount());
        assertEquals(0, manager.benchmarkLiveCount());
        verify(eventPublisher).publishEvent(any(AcpSlotFreedEvent.class));
        try (var cleanup = activities.tryBeginCleanup(judge)) {
            assertNotNull(cleanup, "Recovery must release its cleanup permit");
        }
    }

    @Test
    void waitingJudgeGetsNextBenchmarkSlotBeforeAnotherCandidate() {
        AcpProcessManager manager = manager();
        manager.setBenchmarkJudgePending(true);
        RunEntity candidate = run(true);
        assertFalse(manager.hasCapacity(candidate.getId()));
        assertThrows(AcpProcessLimitReachedException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(candidate), "test"));
        assertTrue(manager.hasCapacity(run(false).getId()));
        UUID judge = UUID.randomUUID();
        assertTrue(manager.reserveBenchmarkSlot(judge));
        manager.releaseBenchmarkSlot(judge);
        manager.setBenchmarkJudgePending(false);
        assertTrue(manager.hasCapacity(candidate.getId()));
    }

    @Test
    void assistantJudgeAndRunCompeteAtomicallyForTheLastGlobalSlot() throws Exception {
        AcpProcessManager manager = manager();
        limits.set(new AcpCapacityLimits(3, 2, 1));
        manager.acquireAssistantSlot(UUID.randomUUID());
        assertTrue(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(12)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                int kind = i % 3;
                tasks.add(pool.submit(() -> {
                    try {
                        start.await();
                        if (kind == 0) manager.acquireAssistantSlot(UUID.randomUUID());
                        else if (kind == 1) { if (!manager.reserveBenchmarkSlot(UUID.randomUUID())) return; }
                        else manager.ensureRunProcess(AcpRuntimeSnapshots.run(run(false)), "test");
                        admitted.incrementAndGet();
                    } catch (AcpProcessLimitReachedException expected) {
                    } catch (InterruptedException ex) { throw new AssertionError(ex); }
                }));
            }
            start.countDown();
            for (Future<?> task : tasks) task.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, admitted.get());
        assertEquals(3, manager.liveCount());
        UUID probe = manager.acquireTransientSlot();
        assertEquals(4, manager.liveCount());
        assertThrows(AcpProcessLimitReachedException.class, manager::acquireTransientSlot);
        manager.releaseTransientSlot(probe);
        manager.releaseTransientSlot(probe);
        assertEquals(3, manager.liveCount());
    }

    @Test
    void candidatesAndJudgesShareQuotaButOrdinaryRunsCanUseRemainingSlots() {
        AcpProcessManager manager = manager();
        RunEntity candidate = run(true);
        var process = manager.ensureRunProcess(AcpRuntimeSnapshots.run(candidate), "test");
        assertSame(process, manager.ensureRunProcess(AcpRuntimeSnapshots.run(candidate), "test"));
        assertEquals(1, manager.benchmarkLiveCount());
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        assertThrows(AcpProcessLimitReachedException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(run(true)), "test"));
        manager.ensureRunProcess(AcpRuntimeSnapshots.run(run(false)), "test");
        assertEquals(2, manager.liveCount());
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        manager.stop(candidate.getId(), "finished");
        assertEquals(0, manager.snapshot().benchmarkLiveSessions());
        UUID judge = UUID.randomUUID();
        assertTrue(manager.reserveBenchmarkSlot(judge));
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        RunEntity judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        manager.ensureRunProcess(AcpRuntimeSnapshots.run(judgeRun), "test");
        assertEquals(2, manager.liveCount());
        assertEquals(1, manager.benchmarkLiveCount());
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        manager.releaseBenchmarkSlot(judge);
        manager.releaseBenchmarkSlot(judge);
        assertEquals(1, manager.liveCount());
        assertEquals(0, manager.snapshot().benchmarkLiveSessions());
    }

    @Test
    void failedSpawnReturnsReservationAndLoweringLimitsDoesNotKillActiveProcesses() {
        AcpProcessManager manager = manager();
        RunEntity candidate = run(true);
        when(paths.resolveRunRoot(candidate.getWorkspaceRoot(), candidate.getId())).thenThrow(new IllegalStateException("workspace missing"));
        assertThrows(RuntimeException.class, () -> manager.ensureRunProcess(AcpRuntimeSnapshots.run(candidate), "test"));
        assertEquals(0, manager.liveCount());
        var ordinary = run(false);
        var process = manager.ensureRunProcess(AcpRuntimeSnapshots.run(ordinary), "test");
        UUID assistant = UUID.randomUUID();
        manager.acquireAssistantSlot(assistant);
        limits.set(new AcpCapacityLimits(1, 0, 0));
        assertTrue(process.process().isAlive());
        assertSame(process, manager.ensureRunProcess(AcpRuntimeSnapshots.run(ordinary), "test"));
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        assertThrows(AcpProcessLimitReachedException.class, () -> manager.acquireAssistantSlot(UUID.randomUUID()));
        manager.releaseAssistantSlot(assistant);
        manager.releaseAssistantSlot(assistant);
        assertEquals(1, manager.liveCount());
    }

    @Test
    void benchmarkQuotaCanEvictItsIdleGateProcessEvenWhenGlobalCapacityIsFree() {
        AcpProcessManager manager = manager();
        RunEntity candidate = run(true);
        var process = manager.ensureRunProcess(AcpRuntimeSnapshots.run(candidate), "test");
        candidate.setStatus(RunStatus.WAITING_GATE);
        assertTrue(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        assertFalse(process.process().isAlive());
        assertEquals(1, manager.liveCount());
        assertEquals(1, manager.benchmarkLiveCount());
    }
}
