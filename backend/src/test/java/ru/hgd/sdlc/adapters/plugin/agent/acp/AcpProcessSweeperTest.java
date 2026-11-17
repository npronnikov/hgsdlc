package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class AcpProcessSweeperTest {

    @Test
    void sweepDoesNotSuspendProcessYoungerThanTimeout() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-a"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now())
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).stop(Mockito.any(), Mockito.any());
        Mockito.verify(settingsService).getAcpGateIdleTimeoutSeconds();
        Mockito.verify(settingsService, Mockito.never()).getAcpIdleTimeoutSeconds();
    }

    // wf_68069663 #3: a dead entry of a gate-wait run is invisible to liveProcesses()
    // and must be collected by the sweep without waiting for the idle timeout.
    @Test
    void sweepCollectsDeadEntryOfGateWaitRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(false);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-dead-gate"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now())
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.HUMAN_TAKEOVER)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager).collectDeadGateWaitProcess(runId);
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).stop(Mockito.any(), Mockito.any());
    }

    // Dead entries of non-gate-wait runs (e.g. RUNNING) are not the sweeper's to
    // collect: the run's EOF path drives them to a terminal transition and stop().
    @Test
    void sweepLeavesDeadEntryOfRunningRunToEofPath() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(false);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-dead-running"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.now())
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).stop(Mockito.any(), Mockito.any());
    }

    // Insurance branch: a process whose run already reached a terminal status holds an
    // acp_max_live_processes slot nobody will ever use — every terminal transition path
    // is supposed to stop() on its own, the sweep only backstops a missed one.
    @Test
    void sweepStopsLiveProcessOfTerminalRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-terminal"),
                Instant.now().minusSeconds(600),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now().minusSeconds(600))
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.COMPLETED)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager).stop(runId, "run reached terminal status");
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
    }

    // A terminal run's dead entry is collected by the same stop() branch: a live slot is
    // not the only leak, a stale tracked entry pollutes the registry forever otherwise.
    @Test
    void sweepStopsDeadEntryOfTerminalRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(false);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-terminal-dead"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.ACTIVE, Instant.now())
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager).stop(runId, "run reached terminal status");
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
    }

    // PUBLISH_FAILED is active (retry-publish may resume the run), so the sweep must not
    // stop its process: the publish-failure path stops it itself right after the
    // PUBLISH_FAILED transaction commits, and a sweep stop could race a retry respawn.
    @Test
    void sweepLeavesProcessOfPublishFailedRunToPublishPath() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-publish-failed"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now())
        );
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.PUBLISH_FAILED)
                .build();
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager, Mockito.never()).stop(Mockito.any(), Mockito.any());
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
    }

    // Synthetic owners are not persisted as runs (benchmark judge spawns a transient
    // RunEntity with a random id, assistant sessions live in their own store): the DB
    // lookup must leave them alone instead of failing or stopping them.
    @Test
    void sweepLeavesProcessOfUnpersistedOwnerAlone() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID ownerId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        AcpRunProcess ownerProcess = new AcpRunProcess(
                ownerId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/judge"),
                Instant.now(),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now())
        );
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(ownerProcess));
        Mockito.when(runRepository.findById(ownerId)).thenReturn(Optional.empty());
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepStaleProcesses();

        Mockito.verify(processManager, Mockito.never()).stop(Mockito.any(), Mockito.any());
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
    }
}
