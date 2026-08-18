package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
