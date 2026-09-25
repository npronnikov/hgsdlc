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
    void sweepIdleGateProcessesDoesNotSuspendProcessYoungerThanTimeout() {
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
        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(processManager.trackedProcesses()).thenReturn(List.of(runProcess));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepIdleGateProcesses();

        Mockito.verifyNoInteractions(runRepository);
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
        Mockito.verify(settingsService).getAcpGateIdleTimeoutSeconds();
        Mockito.verify(settingsService, Mockito.never()).getAcpIdleTimeoutSeconds();
    }

    // wf_68069663 #3: a dead entry of a gate-wait run is invisible to liveProcesses()
    // and must be collected by the sweep without waiting for the idle timeout.
    @Test
    void sweepIdleGateProcessesCollectsDeadEntryOfGateWaitRun() {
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

        sweeper.sweepIdleGateProcesses();

        Mockito.verify(processManager).collectDeadGateWaitProcess(runId);
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
    }

    // Dead entries of non-gate-wait runs (e.g. RUNNING) are not the sweeper's to
    // collect: the run's EOF path drives them to a terminal transition and stop().
    @Test
    void sweepIdleGateProcessesLeavesDeadEntryOfRunningRunToEofPath() {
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

        sweeper.sweepIdleGateProcesses();

        Mockito.verify(processManager, Mockito.never()).collectDeadGateWaitProcess(Mockito.any());
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
    }
}
