package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

class AcpProcessManagerTest {

    @Test
    void ensureRunProcessFailsFastWhenLiveProcessLimitIsReached() throws Exception {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                runRepository,
                new ObjectMapper()
        );
        UUID liveRunId = UUID.randomUUID();
        Process liveProcess = Mockito.mock(Process.class);
        Mockito.when(liveProcess.isAlive()).thenReturn(true);
        Mockito.when(liveProcess.pid()).thenReturn(1001L);
        putProcess(manager, new AcpRunProcess(
                liveRunId,
                "qwen",
                "qwen --acp",
                liveProcess,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-a"),
                Instant.parse("2026-07-15T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-15T00:00:01Z"))
        ));
        Mockito.when(settingsService.getAcpMaxLiveProcesses()).thenReturn(1);
        RunEntity secondRun = RunEntity.builder().id(UUID.randomUUID()).build();

        AcpProcessLimitReachedException ex = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> manager.ensureRunProcess(secondRun, "codex")
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", ex.getErrorCode());
        Assertions.assertEquals(1, ex.getDetails().get("max_live_processes"));
        Assertions.assertEquals(1, ex.getDetails().get("live_processes"));
        Assertions.assertEquals(secondRun.getId().toString(), ex.getDetails().get("run_id"));
        Assertions.assertEquals("codex", ex.getDetails().get("coding_agent"));
        Mockito.verify(settingsService, Mockito.never()).getRuntimeAgentLaunchCommand(Mockito.anyString());
        Mockito.verifyNoInteractions(runWorkspacePaths, runRepository);
    }

    @Test
    void sweeperSuspendsIdleGateProcessWithoutChangingRunStatus() throws Exception {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AcpProcessManager manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                runRepository,
                new ObjectMapper()
        );
        UUID runId = UUID.randomUUID();
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.isAlive()).thenReturn(true);
        Mockito.when(process.pid()).thenReturn(1001L);
        Mockito.when(process.descendants()).thenReturn(Stream.empty());
        Mockito.when(process.waitFor(Mockito.anyLong(), Mockito.eq(TimeUnit.SECONDS))).thenReturn(true);
        putProcess(manager, new AcpRunProcess(
                runId,
                "qwen",
                "qwen --acp",
                process,
                Mockito.mock(AcpClientSideConnection.class),
                Path.of("/tmp/run-a"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.EPOCH)
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(1001L)
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .build();
        Mockito.when(settingsService.getAcpIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
        AcpProcessSweeper sweeper = new AcpProcessSweeper(manager, runRepository, settingsService);

        sweeper.sweepIdleGateProcesses();

        Assertions.assertEquals(RunStatus.WAITING_GATE, run.getStatus());
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, run.getAcpProcessStatus());
        Assertions.assertNull(run.getAcpProcessPid());
        Mockito.verify(process).destroy();
        Mockito.verify(runRepository).save(run);
    }

    @SuppressWarnings("unchecked")
    private void putProcess(AcpProcessManager manager, AcpRunProcess process) throws Exception {
        Field field = AcpProcessManager.class.getDeclaredField("processes");
        field.setAccessible(true);
        ConcurrentHashMap<UUID, AcpRunProcess> processes =
                (ConcurrentHashMap<UUID, AcpRunProcess>) field.get(manager);
        processes.put(process.runId(), process);
    }
}
