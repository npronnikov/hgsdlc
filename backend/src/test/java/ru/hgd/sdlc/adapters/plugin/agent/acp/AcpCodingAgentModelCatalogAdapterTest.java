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
        Mockito.when(connection.newSession(Mockito.any())).thenReturn(new AcpClientSideConnection.SessionResult(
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
                Mockito.eq(Map.of())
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
        Mockito.when(connection.newSession(Mockito.any())).thenThrow(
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
                Mockito.eq(Map.of())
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
}
