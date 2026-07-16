package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

class AcpRuntimeAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void executeAskTurnStopsProcessWhenAcpRuntimeTimeoutCodeIsThrown() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Process process = Mockito.mock(Process.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                process,
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(run, "codex")).thenReturn(runProcess);
        Mockito.when(connection.loadSession(tempDir, "session-1"))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"));

        AcpRuntimeException ex = Assertions.assertThrows(
                AcpRuntimeException.class,
                () -> adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                        run,
                        UUID.randomUUID(),
                        "codex",
                        tempDir,
                        "question",
                        tempDir.resolve("stdout.log"),
                        null,
                        "session-1"
                ), Mockito.mock(AcpTurnListener.class))
        );

        Assertions.assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        Mockito.verify(processManager).stop(runId, "ACP ask timeout");
    }

    @Test
    void executeAskTurnUsesEnsureRunProcessForSuspendedRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Process process = Mockito.mock(Process.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .acpProcessStatus(AcpProcessStatus.SUSPENDED)
                .build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                process,
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(run, "codex")).thenReturn(runProcess);
        Mockito.when(connection.loadSession(tempDir, "session-1"))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));

        AcpTurnResult result = adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                run,
                UUID.randomUUID(),
                "codex",
                tempDir,
                "question",
                tempDir.resolve("stdout.log"),
                null,
                "session-1"
        ), Mockito.mock(AcpTurnListener.class));

        Assertions.assertEquals("answer", result.text());
        Mockito.verify(processManager).ensureRunProcess(run, "codex");
        Mockito.verify(connection).loadSession(tempDir, "session-1");
    }
}
