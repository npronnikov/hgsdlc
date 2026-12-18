package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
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
    final SettingsService settings = mock(SettingsService.class);
    final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    final Map<UUID, RunEntity> records = new ConcurrentHashMap<>();
    final Map<Process, AtomicBoolean> alive = new ConcurrentHashMap<>();

    AcpProcessManager manager() {
        when(settings.getAcpCapacityLimits()).thenAnswer(call -> limits.get());
        when(runs.findById(any())).thenAnswer(call -> Optional.ofNullable(records.get(call.getArgument(0))));
        when(paths.resolveRunWorkspaceRoot(any())).thenAnswer(call -> root.resolve(((RunEntity) call.getArgument(0)).getId().toString()));
        when(launcher.startRun(anyString(), any(Path.class), any(UUID.class), anyList(), anyMap(), nullable(Path.class)))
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
        return new AcpProcessManager(settings, paths, runs, new ObjectMapper(), mock(ApplicationEventPublisher.class), launcher);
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

        var error = assertThrows(AcpRuntimeException.class, () -> manager.ensureRunProcess(stale, "opencode"));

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
        var first = manager.ensureRunProcess(judgeRun, "test");
        manager.stop(judge, "ACP prompt timeout");
        assertFalse(first.process().isAlive());
        assertEquals(1, manager.liveCount());
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        var restarted = manager.ensureRunProcess(judgeRun, "test");
        assertTrue(restarted.process().isAlive());
        assertEquals(1, manager.liveCount());
        alive.get(restarted.process()).set(false); // Unexpected process death also keeps the worker's reservation.
        assertEquals(1, manager.liveCount());
        var afterDeath = manager.ensureRunProcess(judgeRun, "test");
        assertTrue(afterDeath.process().isAlive());
        manager.releaseBenchmarkSlot(judge);
        assertFalse(afterDeath.process().isAlive());
        assertEquals(0, manager.liveCount());
    }

    @Test
    void waitingJudgeGetsNextBenchmarkSlotBeforeAnotherCandidate() {
        AcpProcessManager manager = manager();
        manager.setBenchmarkJudgePending(true);
        RunEntity candidate = run(true);
        assertFalse(manager.hasCapacity(candidate.getId()));
        assertThrows(AcpProcessLimitReachedException.class, () -> manager.ensureRunProcess(candidate, "test"));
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
                        else manager.ensureRunProcess(run(false), "test");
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
        var process = manager.ensureRunProcess(candidate, "test");
        assertSame(process, manager.ensureRunProcess(candidate, "test"));
        assertEquals(1, manager.benchmarkLiveCount());
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        assertFalse(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        assertThrows(AcpProcessLimitReachedException.class, () -> manager.ensureRunProcess(run(true), "test"));
        manager.ensureRunProcess(run(false), "test");
        assertEquals(2, manager.liveCount());
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        manager.stop(candidate.getId(), "finished");
        assertEquals(0, manager.snapshot().benchmarkLiveSessions());
        UUID judge = UUID.randomUUID();
        assertTrue(manager.reserveBenchmarkSlot(judge));
        assertEquals(1, manager.snapshot().benchmarkLiveSessions());
        RunEntity judgeRun = RunEntity.builder().id(judge).launchSource(RunLaunchSource.BENCHMARK).build();
        manager.ensureRunProcess(judgeRun, "test");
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
        when(paths.resolveRunWorkspaceRoot(candidate)).thenThrow(new IllegalStateException("workspace missing"));
        assertThrows(RuntimeException.class, () -> manager.ensureRunProcess(candidate, "test"));
        assertEquals(0, manager.liveCount());
        var ordinary = run(false);
        var process = manager.ensureRunProcess(ordinary, "test");
        UUID assistant = UUID.randomUUID();
        manager.acquireAssistantSlot(assistant);
        limits.set(new AcpCapacityLimits(1, 0, 0));
        assertTrue(process.process().isAlive());
        assertSame(process, manager.ensureRunProcess(ordinary, "test"));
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
        var process = manager.ensureRunProcess(candidate, "test");
        candidate.setStatus(RunStatus.WAITING_GATE);
        assertTrue(manager.reserveBenchmarkSlot(UUID.randomUUID()));
        assertFalse(process.process().isAlive());
        assertEquals(1, manager.liveCount());
        assertEquals(1, manager.benchmarkLiveCount());
    }
}
