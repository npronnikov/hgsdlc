package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AcpProcessSweeperTest {
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final AcpProcessSettings settings = mock(AcpProcessSettings.class);
    private final IntSupplier gateIdleTimeout = mock(IntSupplier.class);
    private final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    private final AcpProcessManager manager = new AcpProcessManager(settings, mock(RunWorkspacePaths.class), new WorkerRunProcessStateService(runs),
            new ObjectMapper(), event -> {}, launcher);
    private final AcpProcessSweeper sweeper = new AcpProcessSweeper(manager, gateIdleTimeout);
    private final UUID runId = UUID.randomUUID();

    @TempDir
    Path workspace;

    @BeforeEach
    void configureIdleTimeout() {
        when(gateIdleTimeout.getAsInt()).thenReturn(30);
    }

    @Test
    void sweepDoesNotSuspendProcessYoungerThanTimeout() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.now());
        var run = persistRun(RunStatus.WAITING_GATE);

        sweeper.sweepStaleProcesses();

        assertThat(manager.trackedProcesses()).containsExactly(process);
        assertThat(run.getAcpProcessStatus()).isEqualTo(AcpProcessStatus.IDLE);
        verify(gateIdleTimeout).getAsInt();
    }

    @Test
    void sweepCollectsDeadEntryOfGateWaitRun() {
        var process = trackProcess(false, AcpProcessStatus.IDLE, Instant.now());
        var run = persistRun(RunStatus.HUMAN_TAKEOVER);

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        assertThat(run.getAcpProcessStatus()).isEqualTo(AcpProcessStatus.SUSPENDED);
        assertThat(run.getAcpProcessPid()).isNull();
    }

    @Test
    void sweepLeavesDeadEntryOfRunningRunToEofPath() {
        var process = trackProcess(false, AcpProcessStatus.ACTIVE, Instant.EPOCH);
        persistRun(RunStatus.RUNNING);

        sweeper.sweepStaleProcesses();

        assertThat(manager.trackedProcesses()).containsExactly(process);
    }

    @Test
    void sweepStopsLiveProcessOfTerminalRun() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        var run = persistRun(RunStatus.COMPLETED);

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        assertThat(run.getAcpProcessStatus()).isEqualTo(AcpProcessStatus.STOPPED);
    }

    @Test
    void sweepStopsDeadEntryOfTerminalRun() {
        var process = trackProcess(false, AcpProcessStatus.ACTIVE, Instant.now());
        var run = persistRun(RunStatus.FAILED);

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        assertThat(run.getAcpProcessStatus()).isEqualTo(AcpProcessStatus.STOPPED);
    }

    @Test
    void sweepLeavesProcessOfPublishFailedRunToPublishPath() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        persistRun(RunStatus.PUBLISH_FAILED);

        sweeper.sweepStaleProcesses();

        assertThat(manager.trackedProcesses()).containsExactly(process);
    }

    @Test
    void sweepLeavesProcessOfUnpersistedOwnerAlone() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);

        sweeper.sweepStaleProcesses();

        assertThat(manager.trackedProcesses()).containsExactly(process);
    }

    @Test
    void sweepSuspendsExpiredRunSessionOnlyAfterGateAskReleasesIt() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        var run = persistRun(RunStatus.WAITING_GATE);
        run.setRunSessionId("run-session");
        var state = managedProcessState();
        var worker = launcher.managedWorker();
        var waiting = new OwnedRun(new RunWork(runId, worker.workerId(), worker.incarnationId(), 42, "gate", null),
                RunStatus.WAITING_GATE);
        when(state.snapshot(worker, runId)).thenReturn(Optional.of(waiting));
        when(state.clear(eq(waiting), eq(AcpProcessStatus.SUSPENDED), any())).thenReturn(true);
        assertThat(manager.tryAcquireGateAskProcess(runId)).isTrue();

        sweeper.sweepStaleProcesses();

        assertThat(manager.trackedProcesses()).containsExactly(process);
        verifyNoInteractions(state);
        manager.releaseGateAskProcess(runId);

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        verify(state).clear(eq(waiting), eq(AcpProcessStatus.SUSPENDED), any());
    }

    @Test
    void sweepCannotStopReplacementForTheSameRun() {
        var stale = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        var replacement = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        persistRun(RunStatus.WAITING_GATE);

        manager.sweepProcess(stale, Instant.now());

        assertThat(manager.trackedProcesses()).containsExactly(replacement);
        verifyNoInteractions(launcher);
    }

    @Test
    void sweepDisposesLostOwnerProcessWithoutUpdatingRunOrWorkspaceMarker() throws Exception {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        var newOwnerRun = persistRun(RunStatus.RUNNING);
        var state = managedProcessState();
        var worker = launcher.managedWorker();
        var marker = workspace.resolve(".hgsdlc/acp/process.json");
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "{}");

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        verify(state).snapshot(worker, runId);
        assertThat(Files.readString(marker)).isEqualTo("{}");
        assertThat(newOwnerRun.getAcpProcessStatus()).isEqualTo(AcpProcessStatus.IDLE);
        assertThat(newOwnerRun.getAcpProcessPid()).isEqualTo(1234L);
        verifyNoMoreInteractions(state);
    }

    @Test
    void sweepClearsWithTheFenceCapturedBeforeStopping() {
        var process = trackProcess(true, AcpProcessStatus.IDLE, Instant.EPOCH);
        var state = managedProcessState();
        var worker = launcher.managedWorker();
        var waiting = new OwnedRun(new RunWork(runId, worker.workerId(), worker.incarnationId(), 42, "gate", null),
                RunStatus.WAITING_GATE);
        var resumed = new OwnedRun(new RunWork(runId, worker.workerId(), worker.incarnationId(), 43, "next", null),
                RunStatus.RUNNING);
        when(state.snapshot(worker, runId)).thenReturn(Optional.of(waiting));
        doAnswer(invocation -> {
            when(state.snapshot(worker, runId)).thenReturn(Optional.of(resumed));
            return null;
        }).when(launcher).stop(any());

        sweeper.sweepStaleProcesses();

        assertStopped(process);
        verify(state).clear(eq(waiting), eq(AcpProcessStatus.SUSPENDED), any());
    }

    @SuppressWarnings("unchecked")
    private AcpRunProcess trackProcess(boolean alive, AcpProcessStatus status, Instant lastSeenAt) {
        var process = mock(Process.class);
        when(process.isAlive()).thenReturn(alive);
        var tracked = new AcpRunProcess(runId, "qwen", "qwen --acp", process,
                mock(AcpClientSideConnection.class), workspace, Instant.EPOCH,
                new AcpRunProcess.State(status, lastSeenAt));
        var processes = (Map<UUID, AcpRunProcess>) ReflectionTestUtils.getField(manager, "processes");
        processes.put(runId, tracked);
        return tracked;
    }

    private RunEntity persistRun(RunStatus status) {
        var run = RunEntity.builder().id(runId).status(status)
                .acpProcessStatus(AcpProcessStatus.IDLE).acpProcessPid(1234L).build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        return run;
    }

    private OwnedAcpProcessState managedProcessState() {
        var state = mock(OwnedAcpProcessState.class);
        manager.setOwnedProcessState(state);
        when(launcher.managedWorker()).thenReturn(new Identity("worker", UUID.randomUUID()));
        return state;
    }

    private void assertStopped(AcpRunProcess process) {
        assertThat(manager.trackedProcesses()).isEmpty();
        verify(launcher).stop(new AcpProcessLauncher.StartedAcpProcess(process.command(), process.process(),
                process.connection(), process.startedAt()));
    }
}
