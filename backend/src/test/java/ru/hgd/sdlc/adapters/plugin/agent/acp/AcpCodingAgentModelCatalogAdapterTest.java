package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

class AcpCodingAgentModelCatalogAdapterTest {
    @TempDir
    Path tempDir;

    @Test
    void loadsOrderedModelsAndAlwaysStopsProbe() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenReturn(new AcpClientSideConnection.SessionResult(
                "session-1",
                new AcpClientSideConnection.SessionModelState(
                        List.of(
                                new AcpClientSideConnection.ModelInfo("model-a", "Model A", "first"),
                                new AcpClientSideConnection.ModelInfo("model-b", "Model B", "second")
                        ),
                        "model-a"
                )
        ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.start(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        List<AcpModelInfo> result = adapter.loadModels("codex");

        Assertions.assertEquals(List.of("model-a", "model-b"), result.stream().map(AcpModelInfo::modelId).toList());
        Mockito.verify(processManager).acquireTransientSlot();
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot();
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void wrapsProtocolFailureAndStillReleasesResources() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenThrow(
                new AcpRuntimeException("ACP_REQUEST_FAILED", "secret /tmp/workspace command")
        );
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "secret-command",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.start(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> adapter.loadModels("codex")
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
        Assertions.assertFalse(exception.getMessage().contains("secret-command"));
        Assertions.assertFalse(exception.getMessage().contains("/tmp/workspace"));
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot();
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void treatsMissingSessionModelStateAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30)
        );

        Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
    }

    @Test
    void treatsMissingAvailableModelsAsEmptyCatalog() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(null, null)
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30)
        );

        Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
    }

    @Test
    void ignoresNullEntriesInAvailableModels() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                Arrays.asList(
                                        null,
                                        new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)
                                ),
                                "model-a"
                        )
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30)
        );

        List<AcpModelInfo> models = adapter.loadModels("codex");

        Assertions.assertEquals(List.of("model-a"), models.stream().map(AcpModelInfo::modelId).toList());
    }

    @Test
    void sharesOneDeadlineAcrossInitializationAndSessionCreation() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.start(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenAnswer(invocation -> {
            Thread.sleep(20);
            return started;
        });
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir,
                Duration.ofMillis(200)
        );

        adapter.loadModels("codex");

        org.mockito.ArgumentCaptor<Duration> initializeTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        org.mockito.ArgumentCaptor<Duration> sessionTimeout = org.mockito.ArgumentCaptor.forClass(Duration.class);
        Mockito.verify(launcher).start(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                initializeTimeout.capture()
        );
        Mockito.verify(connection).newSession(Mockito.any(), sessionTimeout.capture());
        Assertions.assertTrue(sessionTimeout.getValue().compareTo(initializeTimeout.getValue()) < 0);
    }

    @Test
    void logsProcessAndWorkspaceCleanupFailures() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        );
        Mockito.when(launcher.start(
                Mockito.eq("codex"),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(started);
        Mockito.doThrow(new IllegalStateException("stop failed")).when(launcher).stop(started);
        AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
                launcher,
                processManager,
                tempDir
        );
        Logger logger = (Logger) LoggerFactory.getLogger(AcpCodingAgentModelCatalogAdapter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try (MockedStatic<FileSystemUtils> cleanup = Mockito.mockStatic(FileSystemUtils.class)) {
            cleanup.when(() -> FileSystemUtils.deleteRecursively(Mockito.any(Path.class)))
                    .thenThrow(new IOException("delete failed"));

            Assertions.assertEquals(List.of(), adapter.loadModels("codex"));
        } finally {
            logger.detachAppender(appender);
        }

        List<String> warnings = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("process cleanup failed")));
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("workspace cleanup failed")));
        Mockito.verify(processManager).releaseTransientSlot();
    }

    private AcpProcessLauncher launcherReturning(AcpClientSideConnection connection) {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                "codex-acp",
                Mockito.mock(Process.class),
                connection
        ));
        return launcher;
    }
}
