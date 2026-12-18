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
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AcpAgentModelProbeTest {
    @TempDir
    Path tempDir;

    @Test
    void workerProbePreservesTheStageOfAnAcpInitializationFailure() {
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.start(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.anyList(),
                        Mockito.anyMap(), Mockito.any(Duration.class)))
                .thenThrow(new AcpProcessLauncher.InitializationFailure(
                        new AcpRuntimeException("ACP_CALL_FAILED", "handshake rejected")));
        var probe = new AcpAgentModelProbe(launcher, Mockito.mock(AcpProcessManager.class), tempDir,
                Duration.ofSeconds(2), null);
        assertThatThrownBy(() -> probe.probeModels("qwen"))
                .isInstanceOfSatisfying(AcpModelProbeException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AcpModelProbeException.Reason.ACP_INITIALIZE_FAILED));
    }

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
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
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
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        List<AcpModelInfo> result = probe.probeModels("codex");

        Assertions.assertEquals(List.of("model-a", "model-b"), result.stream().map(AcpModelInfo::modelId).toList());
        Mockito.verify(processManager).acquireTransientSlot();
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void materializesRuntimeAgentSettingsBeforeStartingProbe() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(List.of(), null)
                ));
        AcpProcessLauncher launcher = launcherReturning(connection);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        RunWorkspaceBootstrap workspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30),
                workspaceBootstrap
        );

        probe.probeModels("codex");

        var order = Mockito.inOrder(workspaceBootstrap, launcher);
        order.verify(workspaceBootstrap).materializeAgentSettingsJson(Mockito.eq("codex"), Mockito.any(Path.class));
        order.verify(launcher).start(
                Mockito.eq("codex"),
                Mockito.any(Path.class),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void wrapsProtocolFailureAndStillReleasesResources() throws Exception {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class))).thenThrow(
                new AcpRuntimeException("ACP_REQUEST_FAILED", "secret /tmp/workspace command")
        );
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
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
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        AcpModelProbeException exception = Assertions.assertThrows(
                AcpModelProbeException.class,
                () -> probe.probeModels("codex")
        );

        Assertions.assertEquals(AcpModelProbeException.Reason.ACP_SESSION_FAILED, exception.reason());
        Assertions.assertFalse(exception.getMessage().contains("secret-command"));
        Assertions.assertFalse(exception.getMessage().contains("/tmp/workspace"));
        Mockito.verify(launcher).stop(started);
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
        try (Stream<Path> remaining = Files.list(tempDir)) {
            Assertions.assertEquals(0, remaining.count());
        }
    }

    @Test
    void rethrowsProcessLimitReachedInsteadOfMaskingItAsCatalogUnavailable() throws Exception {
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        Mockito.doThrow(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                Map.of("max_live_processes", 5, "live_processes", 5, "process_kind", "model_probe")
        )).when(processManager).acquireTransientSlot();
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );

        AcpProcessLimitReachedException exception = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> probe.probeModels("codex")
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", exception.getErrorCode());
        Mockito.verify(launcher, Mockito.never()).start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(Duration.class)
        );
        Mockito.verify(processManager, Mockito.never()).releaseTransientSlot(Mockito.any());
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
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30), null
        );

        Assertions.assertEquals(List.of(), probe.probeModels("codex"));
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
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofSeconds(30), null
        );

        Assertions.assertEquals(List.of(), probe.probeModels("codex"));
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
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(30), null
        );

        List<AcpModelInfo> models = probe.probeModels("codex");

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
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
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
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir,
                Duration.ofMillis(200), null
        );

        probe.probeModels("codex");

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
        Mockito.lenient().when(processManager.acquireTransientSlot()).thenAnswer(call -> java.util.UUID.randomUUID());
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
        AcpAgentModelProbe probe = new AcpAgentModelProbe(
                launcher,
                processManager,
                tempDir, Duration.ofSeconds(30), null
        );
        Logger logger = (Logger) LoggerFactory.getLogger(AcpAgentModelProbe.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try (MockedStatic<FileSystemUtils> cleanup = Mockito.mockStatic(FileSystemUtils.class)) {
            cleanup.when(() -> FileSystemUtils.deleteRecursively(Mockito.any(Path.class)))
                    .thenThrow(new IOException("delete failed"));

            Assertions.assertEquals(List.of(), probe.probeModels("codex"));
        } finally {
            logger.detachAppender(appender);
        }

        List<String> warnings = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("process cleanup failed")));
        Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains("workspace cleanup failed")));
        Mockito.verify(processManager).releaseTransientSlot(Mockito.any());
    }

    @Test
    void unconfirmedManagedProbeRetainsWorkspaceAndCapacity() {
        var connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session", new AcpClientSideConnection.SessionModelState(List.of(), null)));
        var launcher = Mockito.mock(AcpProcessLauncher.class);
        var processManager = Mockito.mock(AcpProcessManager.class);
        var slot = UUID.randomUUID();
        Mockito.when(processManager.acquireTransientSlot()).thenReturn(slot);
        var started = new AcpProcessLauncher.StartedAcpProcess("codex-acp", Mockito.mock(Process.class), connection);
        var workspace = org.mockito.ArgumentCaptor.forClass(Path.class);
        Mockito.when(launcher.start(
                Mockito.eq("codex"), workspace.capture(), Mockito.any(UUID.class), Mockito.eq(List.of()),
                Mockito.eq(Map.of()), Mockito.any(Duration.class))).thenReturn(started);
        Mockito.when(launcher.hasManagedGroup(started.process())).thenReturn(true);
        Mockito.doThrow(AcpCompletionBarrier.error("STOP_UNCONFIRMED", "missing exit proof"))
                .when(launcher).stop(started);
        var probe = new AcpAgentModelProbe(launcher, processManager, tempDir, Duration.ofSeconds(30), null);

        var failure = Assertions.assertThrows(IllegalStateException.class, () -> probe.probeModels("codex"));
        Assertions.assertEquals("ACP model probe cleanup is pending", failure.getMessage());

        Mockito.verify(processManager, Mockito.never()).releaseTransientSlot(slot);
        Assertions.assertTrue(Files.isDirectory(workspace.getValue()));
        var afterStop = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(launcher).deferCleanup(Mockito.eq(started), afterStop.capture());
        afterStop.getValue().run();
        Mockito.verify(processManager).releaseTransientSlot(slot);
        Assertions.assertFalse(Files.exists(workspace.getValue()));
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
