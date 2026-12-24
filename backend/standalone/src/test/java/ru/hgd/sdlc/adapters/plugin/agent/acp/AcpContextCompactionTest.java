package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AcpContextCompactionTest {
    @TempDir Path workspace;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void contextManagementStaysWithTheAgentAndDoesNotReplayThePreparedPrompt(boolean completionLost)
            throws Exception {
        var mapper = new ObjectMapper();
        var manager = mock(AcpProcessManager.class);
        var settings = mock(AcpProcessSettings.class);
        var connection = mock(AcpClientSideConnection.class);
        var adapter = new AcpRuntimeAdapter(manager, settings, mapper);
        var run = RunEntity.builder().id(UUID.randomUUID()).modelResolutionJson("{}").build();
        var process = new AcpRunProcess(run.getId(), "qwen", "qwen --acp", mock(Process.class),
                connection, workspace, Instant.now(), new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now()));
        var model = new AcpClientSideConnection.ModelInfo("model", "Model", "",
                mapper.createObjectNode().put("contextLimit", 256_000));
        var session = new AcpClientSideConnection.SessionResult("session",
                new AcpClientSideConnection.SessionModelState(List.of(model), "model"));
        var promptPath = Files.writeString(workspace.resolve("prompt.md"), "make the requested change");
        var stdout = workspace.resolve("stdout.log");
        var stderr = workspace.resolve("stderr.log");
        String completionMessage = "Agent could not complete its turn after exhausting the context window";
        var completionError = new AcpRuntimeException("ACP_COMPLETION_OBSERVATION_LOST", completionMessage,
                Map.of("original_error_code", "ACP_REQUEST_FAILED"));
        when(settings.getAiTimeoutSeconds()).thenReturn(30);
        when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", stderr)).thenReturn(process);
        when(connection.newSession(eq(workspace), eq(List.of()), any(Duration.class))).thenReturn(session);
        when(manager.beginPreparedPrompt(process)).thenReturn(true);
        when(connection.prompt(eq("session"), eq("make the requested change"), eq(AcpTurnPolicy.AI_NODE),
                any(AcpTurnListener.class), any(Duration.class))).thenAnswer(call -> {
            AcpTurnListener listener = call.getArgument(3);
            listener.onUsage(new TokenUsage(252_000, 5000, 0, 0, 0, 0, 257_000, true, 1, 0, Map.of()),
                    "qwen");
            if (completionLost) {
                throw completionError;
            }
            return new AcpClientSideConnection.PromptTurnResult("end_turn", "completed using the agent context");
        });
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "qwen", workspace, promptPath, stdout,
                stderr, "model", null, AcpSessionOperation.NEW_SESSION, null, null, null, List.of(), List.of(), null);

        try (var prepared = adapter.prepareNodeTurn(request)) {
            verify(connection, never()).prompt(anyString(), anyString(), any(), any(), any());
            if (completionLost) {
                assertSame(completionError, assertThrows(AcpRuntimeException.class, () -> adapter.prompt(prepared)));
                verify(manager).stopPreparedProcess(process, "ACP attempt completion failed");
            } else {
                assertEquals("completed using the agent context", adapter.prompt(prepared).text());
                verify(manager, never()).stopPreparedProcess(eq(process), anyString());
            }
        }
        verify(manager, times(1)).ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", stderr);
        verify(connection, times(1)).prompt(anyString(), anyString(), any(), any(), any());
        verify(connection, never()).loadSession(any(), anyString(), anyList(), any());
    }
}
