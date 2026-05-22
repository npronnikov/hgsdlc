package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class AcpProcessSweeperTest {

    @Test
    void sweepIdleGateProcessesDoesNotSuspendProcessYoungerThanTimeout() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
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
        Mockito.when(processManager.liveProcesses()).thenReturn(List.of(runProcess));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(processManager, runRepository, settingsService);

        sweeper.sweepIdleGateProcesses();

        Mockito.verifyNoInteractions(runRepository);
        Mockito.verify(processManager, Mockito.never()).suspendIdle(Mockito.any());
        Mockito.verify(settingsService).getAcpGateIdleTimeoutSeconds();
        Mockito.verify(settingsService, Mockito.never()).getAcpIdleTimeoutSeconds();
    }
}
