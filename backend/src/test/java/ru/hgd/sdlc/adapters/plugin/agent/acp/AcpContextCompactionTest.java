package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Компактизация контекста ACP-сессии:
 * порог окна достигнут и turn не завершён (end_turn) → команда компактизации
 * отдельным turn-ом → повтор промпта узла;
 * промпт упал агентской ошибкой при контексте за окном → компрессия той же
 * сессии (восстановление) → повтор промпта.
 */
class AcpContextCompactionTest {

    private static final String MODEL_ID = "model-262k";
    private static final long WINDOW = 262_144L;

    @TempDir
    Path tempDir;

    @Test
    void compactsAndContinuesWhenThresholdReached() throws Exception {
        AcpContextCompactionProperties props = compactionProps("/compress");
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = adapter(props, connection);

        doAnswer(invocation -> {
            // порог (80% от 262144) достигнут → watch отменяет turn
            AcpTurnListener listener = invocation.getArgument(3);
            listener.onUsage(new TokenUsage(215_000, 5_000, 0, 0, 0, 0, 220_000, true, 1, 0, Map.of()), "test");
            return new AcpClientSideConnection.PromptTurnResult("cancelled", "");
        }).doAnswer(invocation -> new AcpClientSideConnection.PromptTurnResult("end_turn", "сжато"))
          .doAnswer(invocation -> new AcpClientSideConnection.PromptTurnResult("end_turn", "готово"))
          .when(connection).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));

        AcpTurnResult result = adapter.executeNodeTurnOnce(
                request("сделать аудит"), AcpSessionOperation.NEW_SESSION, new AtomicReference<>(null));

        assertThat(result.stopReason()).isEqualTo("end_turn");
        assertThat(result.text()).isEqualTo("готово");
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection, times(3)).prompt(anyString(), captor.capture(), any(AcpTurnPolicy.class), any(), any(Duration.class));
        assertThat(captor.getAllValues()).containsExactly("сделать аудит", "/compress", "сделать аудит");
        verify(connection).cancel(anyString());
        // перезагрузка: процесс пересоздаётся, сессия загружается заново
        verify(processManager, times(2)).ensureRunProcess(any(), anyString(), any(), any(), any(), any());
        verify(connection).loadSession(any(), anyString(), any(Duration.class));
    }

    @Test
    void compactionKeepsStderrOfBothProcessesAndMarksActive() throws Exception {
        AcpContextCompactionProperties props = compactionProps("/compress");
        AcpClientSideConnection first = mock(AcpClientSideConnection.class);
        AcpClientSideConnection second = mock(AcpClientSideConnection.class);
        AcpProcessManager processManager = mock(AcpProcessManager.class);
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAiTimeoutSeconds()).thenReturn(30);
        when(first.newSession(any(), any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", modelState()));
        when(first.takeStderrTail()).thenReturn("первый процесс stderr");
        when(second.takeStderrTail()).thenReturn("второй процесс stderr");
        when(processManager.ensureRunProcess(any(), anyString(), any(), any(), any(), any()))
                .thenReturn(runProcess(first))
                .thenReturn(runProcess(second));
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(3);
            listener.onUsage(new TokenUsage(215_000, 5_000, 0, 0, 0, 0, 220_000, true, 1, 0, Map.of()), "test");
            return new AcpClientSideConnection.PromptTurnResult("cancelled", "");
        }).doAnswer(invocation -> new AcpClientSideConnection.PromptTurnResult("end_turn", "сжато"))
          .when(first).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));
        when(second.prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "готово"));
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(
                processManager, settings, new ObjectMapper(), new AcpSessionResumeProperties(), props);

        AcpTurnResult result = adapter.executeNodeTurnOnce(
                request("задача"), AcpSessionOperation.NEW_SESSION, new AtomicReference<>(null));

        assertThat(result.text()).isEqualTo("готово");
        assertThat(Files.readString(tempDir.resolve("e.log")))
                .contains("первый процесс stderr")
                .contains("второй процесс stderr");
        verify(processManager, times(2)).markStatus(any(), eq(AcpProcessStatus.ACTIVE));
    }

    @Test
    void recoversSessionWhenPromptFailsOverWindow() throws Exception {
        AcpContextCompactionProperties props = compactionProps("/compress");
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = adapter(props, connection);

        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(3);
            listener.onUsage(new TokenUsage(263_000, 5_000, 0, 0, 0, 0, 268_000, true, 1, 0, Map.of()), "test");
            // производственный путь доставляет агентскую ошибку в обёртке барьера
            // завершения; исходный код сохранён в details.original_error_code
            throw new AcpRuntimeException("ACP_COMPLETION_OBSERVATION_LOST", "Cannot confirm AI attempt completion",
                    Map.of("original_error_code", "ACP_REQUEST_FAILED"));
        }).doAnswer(invocation -> new AcpClientSideConnection.PromptTurnResult("end_turn", "сжато"))
          .doAnswer(invocation -> new AcpClientSideConnection.PromptTurnResult("end_turn", "продолжил и закончил"))
          .when(connection).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));

        AcpTurnResult result = adapter.executeNodeTurnOnce(
                request("сделай аудит"), AcpSessionOperation.NEW_SESSION, new AtomicReference<>(null));

        assertThat(result.stopReason()).isEqualTo("end_turn");
        assertThat(result.text()).isEqualTo("продолжил и закончил");
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection, times(3)).prompt(anyString(), captor.capture(), any(AcpTurnPolicy.class), any(), any(Duration.class));
        assertThat(captor.getAllValues()).containsExactly("сделай аудит", "/compress", "сделай аудит");
    }

    @Test
    void finishedTurnIsNotCompactedEvenIfThresholdReached() throws Exception {
        AcpContextCompactionProperties props = compactionProps("/compress");
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = adapter(props, connection);

        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(3);
            listener.onUsage(new TokenUsage(230_000, 5_000, 0, 0, 0, 0, 235_000, true, 1, 0, Map.of()), "test");
            return new AcpClientSideConnection.PromptTurnResult("end_turn", "готово сразу");
        }).when(connection).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));

        AcpTurnResult result = adapter.executeNodeTurnOnce(
                request("задача"), AcpSessionOperation.NEW_SESSION, new AtomicReference<>(null));

        assertThat(result.text()).isEqualTo("готово сразу");
        verify(connection, times(1)).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));
    }

    @Test
    void noCompactionWithoutCommandForAgent() throws Exception {
        AcpContextCompactionProperties props = new AcpContextCompactionProperties();
        props.setCommands(Map.of("qwen", "/compact")); // gigacode не настроен
        AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = adapter(props, connection);

        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(3);
            listener.onUsage(new TokenUsage(240_000, 5_000, 0, 0, 0, 0, 245_000, true, 1, 0, Map.of()), "test");
            return new AcpClientSideConnection.PromptTurnResult("end_turn", "готово");
        }).when(connection).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));

        AcpTurnResult result = adapter.executeNodeTurnOnce(
                request("задача"), AcpSessionOperation.NEW_SESSION, new AtomicReference<>(null));

        assertThat(result.stopReason()).isEqualTo("end_turn");
        verify(connection, times(1)).prompt(anyString(), anyString(), any(AcpTurnPolicy.class), any(), any(Duration.class));
        verify(connection, Mockito.never()).cancel(anyString());
    }

    @Test
    void resolvesWindowFromCatalogContextLimit() {
        AcpRuntimeAdapter adapter = adapter(compactionProps("/compress"), mock(AcpClientSideConnection.class));
        AcpClientSideConnection.SessionResult session = new AcpClientSideConnection.SessionResult(
                "s1", modelState());
        assertThat(adapter.resolveContextWindowTokens(session, null)).isEqualTo(WINDOW);
        // каталог без окна — настройка по умолчанию
        AcpClientSideConnection.SessionResult bare = new AcpClientSideConnection.SessionResult(
                "s2", new AcpClientSideConnection.SessionModelState(List.of(), "model-x"));
        assertThat(adapter.resolveContextWindowTokens(bare, null))
                .isEqualTo(new AcpContextCompactionProperties().getDefaultContextWindowTokens());
    }

    // ---------------------------------------------------------------- helpers

    private AcpProcessManager processManager;

    private AcpContextCompactionProperties compactionProps(String command) {
        AcpContextCompactionProperties props = new AcpContextCompactionProperties();
        props.setCommands(Map.of("gigacode", command));
        return props;
    }

    private AcpRunProcess runProcess(AcpClientSideConnection connection) {
        return new AcpRunProcess(
                UUID.randomUUID(), "gigacode", "gigacode --acp", Mockito.mock(Process.class),
                connection, tempDir, Instant.now(), "",
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now()));
    }

    private AcpRuntimeAdapter adapter(AcpContextCompactionProperties props, AcpClientSideConnection connection) {
        processManager = mock(AcpProcessManager.class);
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAiTimeoutSeconds()).thenReturn(30);
        AcpRunProcess runProcess = new AcpRunProcess(
                UUID.randomUUID(), "gigacode", "gigacode --acp", Mockito.mock(Process.class),
                connection, tempDir, Instant.now(), "",
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now()));
        when(processManager.ensureRunProcess(any(), anyString(), any(), any(), any(), any())).thenReturn(runProcess);
        when(connection.newSession(any(), any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", modelState()));
        return new AcpRuntimeAdapter(processManager, settings, new ObjectMapper(),
                new AcpSessionResumeProperties(), props);
    }

    private AcpRuntimePort.NodeTurnRequest request(String promptText) throws Exception {
        Path promptFile = tempDir.resolve("prompt.md");
        Files.writeString(promptFile, promptText);
        return new AcpRuntimePort.NodeTurnRequest(
                RunEntity.builder().id(UUID.randomUUID()).build(), null, new NodeExecutionEntity(),
                "gigacode", tempDir, promptFile, tempDir.resolve("o.log"), tempDir.resolve("e.log"),
                null, null, AcpSessionOperation.NEW_SESSION, null, null, null,
                List.of(), Map.of(), "");
    }

    private AcpClientSideConnection.SessionModelState modelState() {
        ObjectNode meta = JsonNodeFactory.instance.objectNode();
        meta.put("contextLimit", WINDOW);
        return new AcpClientSideConnection.SessionModelState(
                List.of(new AcpClientSideConnection.ModelInfo(MODEL_ID, "Test Model", "desc", meta)),
                MODEL_ID);
    }
}
