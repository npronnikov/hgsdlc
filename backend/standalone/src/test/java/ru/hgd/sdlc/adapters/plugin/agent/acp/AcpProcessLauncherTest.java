package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

class AcpProcessLauncherTest {
    @TempDir
    Path tempDir;

    @Test
    void codexHomeInheritsOnlyAuthFromConfiguredSource() throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("source-home"));
        String auth = "{\"test_token\":\"fixture-only\"}";
        Files.writeString(source.resolve("auth.json"), auth);
        Files.writeString(source.resolve("config.toml"), "model = \"fixture\"\n");
        Path workspace = Files.createDirectory(tempDir.resolve("workspace"));
        ProcessBuilder builder = new ProcessBuilder("bash");
        builder.environment().put("CODEX_HOME", source.toString());
        AcpProcessLauncher launcher = new AcpProcessLauncher(Mockito.mock(AcpProcessSettings.class), new ObjectMapper());
        UUID context = UUID.randomUUID();

        launcher.configureProcessEnvironment(builder, context, "codex", workspace);

        Path target = workspace.resolve(".codex-home");
        Assertions.assertEquals(target.toString(), builder.environment().get("CODEX_HOME"));
        Assertions.assertEquals(auth, Files.readString(target.resolve("auth.json")));
        Assertions.assertEquals(auth, Files.readString(source.resolve("auth.json")));
        Assertions.assertFalse(Files.exists(target.resolve("config.toml")));
        Assertions.assertEquals(context.toString(), builder.environment().get("HGSDLC_ACP_RUN_ID"));
        Assertions.assertEquals(workspace.toString(), builder.environment().get("HGSDLC_ACP_WORKSPACE_ROOT"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stopCapturesDescendantsBeforeClosingConnection(boolean closeFails) {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        AcpProcessLauncher launcher = new AcpProcessLauncher(settingsService, new ObjectMapper());
        Process process = Mockito.mock(Process.class);
        ProcessHandle parent = liveHandle(10L);
        ProcessHandle child = liveHandle(11L);
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(process.toHandle()).thenReturn(parent);
        Mockito.when(parent.descendants()).thenReturn(Stream.of(child));
        Mockito.doAnswer(invocation -> {
            Mockito.when(parent.descendants()).thenReturn(Stream.empty());
            if (closeFails) {
                throw new IllegalStateException("transport cleanup failed");
            }
            return null;
        }).when(connection).close();

        launcher.stop(new AcpProcessLauncher.StartedAcpProcess("agent", process, connection));

        Mockito.verify(connection).close();
        Mockito.verify(child).destroy();
        Mockito.verify(parent).destroy();
    }

    @Test
    void managedStopConfirmsExitEvenWhenTransportCleanupFails() throws Exception {
        var owner = Mockito.mock(WorkerRunProcesses.class);
        var process = Mockito.mock(Process.class);
        var connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(owner.manages(process)).thenReturn(true);
        Mockito.doThrow(new IllegalStateException("transport cleanup failed")).when(connection).closeTransport();
        var launcher = new AcpProcessLauncher(Mockito.mock(AcpProcessSettings.class), new ObjectMapper(), owner);

        launcher.stop(new AcpProcessLauncher.StartedAcpProcess("agent", process, connection));

        var order = Mockito.inOrder(owner, connection);
        order.verify(owner).stopAndConfirm(process, Duration.ofSeconds(10));
        order.verify(connection).closeTransport();
    }

    @Test
    void runPathStartDelegatesWithDefaultHandshakeTimeout() {
        AcpProcessLauncher launcher = Mockito.spy(
                new AcpProcessLauncher(Mockito.mock(AcpProcessSettings.class), new ObjectMapper()));
        Path workspace = tempDir.resolve("ws");
        Path stderrDump = tempDir.resolve("agent.stderr.log");
        UUID contextId = UUID.randomUUID();
        AcpProcessLauncher.StartedAcpProcess started = Mockito.mock(AcpProcessLauncher.StartedAcpProcess.class);
        Mockito.doReturn(started).when(launcher).start(
                "claude", workspace, contextId, List.of(), Map.of(), stderrDump, Duration.ofSeconds(240));

        Assertions.assertSame(
                started,
                launcher.start("claude", workspace, contextId, List.of(), Map.of(), stderrDump));

        Mockito.verify(launcher).start(
                "claude", workspace, contextId, List.of(), Map.of(), stderrDump, Duration.ofSeconds(240));
    }

    @Test
    @Timeout(30)
    void handshakeTimeoutCapturesStderrAndStopsRealPeer() throws Exception {
        Path fixture = tempDir.resolve("fixture");
        AcpProcessSettings settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(fixture, "silent"));
        AcpProcessLauncher launcher = new AcpProcessLauncher(settings, new ObjectMapper());
        Path stderrDump = tempDir.resolve("agent.stderr.log");
        try {
            AcpRuntimeException ex = Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.start(
                    "claude", tempDir.resolve("workspace"), UUID.randomUUID(), List.of(), Map.of(),
                    stderrDump, Duration.ofMillis(500)));
            Assertions.assertEquals("ACP_TIMEOUT", ex.getErrorCode());
            Assertions.assertTrue(Files.readString(stderrDump).contains("fixture-started"));
            AcpShellFixture.assertStopped(fixture);
        } finally {
            AcpShellFixture.cleanup(fixture);
        }
    }

    @Test
    @Timeout(30)
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows process termination does not run a POSIX TERM trap")
    void handshakeTimeoutWritesStderrDumpAndKillsTree() throws Exception {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settingsService.getRuntimeAgentLaunchCommand("claude")).thenReturn(
                "trap 'touch handshake-killed.marker; exit 0' TERM; echo agent-crashed 1>&2; while :; do sleep 0.2; done");
        AcpProcessLauncher launcher = new AcpProcessLauncher(settingsService, new ObjectMapper());
        Path workspace = tempDir.resolve("probe-ws");
        Path stderrDump = tempDir.resolve("agent.stderr.log");

        AcpRuntimeException ex = Assertions.assertThrows(
                AcpRuntimeException.class,
                () -> launcher.start(
                        "claude", workspace, UUID.randomUUID(), List.of(), Map.of(), stderrDump, Duration.ofMillis(500)));

        Assertions.assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        Assertions.assertTrue(Files.readString(stderrDump).contains("agent-crashed"));
        Assertions.assertTrue(Files.exists(workspace.resolve("handshake-killed.marker")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(10)
    void managedStopConfirmsExitBeforeClosingTransport(boolean closeConnectionDirectly) throws Exception {
        try (var peer = managedPeer("ready")) {
            var started = peer.launcher.start("claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(2));
            if (closeConnectionDirectly) {
                started.connection().close();
            } else {
                peer.launcher.stop(started);
            }

            Mockito.verify(peer.owner).stopAndConfirm(peer.process, Duration.ofSeconds(10));
            Mockito.verify(peer.process, Mockito.never()).destroy();
            Mockito.verify(peer.process, Mockito.never()).destroyForcibly();
            Assertions.assertTrue(peer.closedAfterStop.get());
        }
    }

    @Test
    @Timeout(10)
    void managedFailedInitializeConfirmsExitBeforeClosingTransportAndCapturesStderr() throws Exception {
        try (var peer = managedPeer("initialize-error")) {
            Path stderrDump = tempDir.resolve("managed.stderr.log");
            var failure = Assertions.assertThrows(AcpRuntimeException.class, () -> peer.launcher.start(
                    "claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), stderrDump, Duration.ofSeconds(2)));

            Assertions.assertEquals("ACP_REQUEST_FAILED", failure.getErrorCode());
            Assertions.assertTrue(Files.readString(stderrDump).contains("fixture-started"));
            Assertions.assertTrue(peer.closedAfterStop.get());
            Mockito.verify(peer.owner).stopAndConfirm(peer.process, Duration.ofSeconds(10));
            Mockito.verify(peer.process, Mockito.never()).destroy();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(10)
    void deferredCleanupWaitsForProofAndRetriesWithoutClosingTransportEarly(boolean unexpectedStopFailure) throws Exception {
        try (var peer = managedPeer("ready")) {
            var stopped = new AtomicBoolean();
            Mockito.doAnswer(call -> {
                if (stopped.get()) {
                    peer.real.destroy();
                    Assertions.assertTrue(peer.real.waitFor(2, TimeUnit.SECONDS));
                    return null;
                }
                if (unexpectedStopFailure) {
                    throw new IllegalStateException("stop operation failed");
                }
                throw new IOException("missing exit proof");
            }).when(peer.owner).stopAndConfirm(Mockito.eq(peer.process), Mockito.any());
            var started = peer.launcher.start("claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(2));
            var failure = Assertions.assertThrows(AcpProcessLauncher.ManagedStopUnconfirmed.class,
                    () -> peer.launcher.stop(started));
            var cleanupCount = new java.util.concurrent.atomic.AtomicInteger();
            peer.launcher.deferCleanup(failure.started(), cleanupCount::incrementAndGet);

            peer.launcher.retryDeferredCleanup();

            Assertions.assertEquals(0, cleanupCount.get());
            Assertions.assertTrue(peer.real.isAlive());
            Mockito.verify(peer.process, Mockito.never()).destroy();
            stopped.set(true);

            peer.launcher.retryDeferredCleanup();
            peer.launcher.retryDeferredCleanup();

            Assertions.assertEquals(1, cleanupCount.get());
            Assertions.assertFalse(peer.real.isAlive());
            Mockito.verify(peer.owner, Mockito.times(3)).stopAndConfirm(Mockito.eq(peer.process), Mockito.any());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(10)
    void unknownManagedStartRequiresProofForTheExactProcess(boolean stopCanBeConfirmed) throws Exception {
        try (var peer = managedPeer("ready")) {
            Mockito.when(peer.owner.spawn(Mockito.any(ProcessExecutionRequest.class))).thenThrow(
                    new StartUnconfirmedException(peer.process, new IOException("internal protocol detail")));
            if (!stopCanBeConfirmed) {
                Mockito.doThrow(new IOException("internal stop detail")).when(peer.owner)
                        .stopAndConfirm(Mockito.eq(peer.process), Mockito.any());
            }

            var failure = Assertions.assertThrows(AcpRuntimeException.class, () -> peer.launcher.start(
                    "claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(2)));

            Mockito.verify(peer.owner).stopAndConfirm(peer.process, Duration.ofSeconds(10));
            Mockito.verify(peer.process, Mockito.never()).destroy();
            Assertions.assertFalse(failure.getMessage().contains("internal"));
            if (stopCanBeConfirmed) {
                Assertions.assertEquals("ACP_PROCESS_START_FAILED", failure.getErrorCode());
                Assertions.assertTrue(peer.closedAfterStop.get());
            } else {
                var unconfirmed = Assertions.assertInstanceOf(AcpProcessLauncher.ManagedStopUnconfirmed.class, failure);
                Assertions.assertSame(peer.process, unconfirmed.started().process());
                Assertions.assertTrue(peer.real.isAlive());
            }
        }
    }

    private ManagedPeer managedPeer(String mode) throws Exception {
        Path fixture = tempDir.resolve("managed-peer");
        String command = AcpShellFixture.command(fixture, mode);
        AcpProcessSettings settings = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude")).thenReturn(command);
        WorkerRunProcesses owner = Mockito.mock(WorkerRunProcesses.class);
        Process process = Mockito.mock(Process.class);
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicBoolean closedAfterStop = new AtomicBoolean();
        Mockito.when(owner.activities()).thenReturn(new RunActivityRegistry());
        Mockito.when(owner.manages(process)).thenReturn(true);
        var real = new ProcessBuilder("bash", "-c", command).directory(tempDir.toFile()).start();
        Mockito.when(process.info()).thenReturn(real.info());
        Mockito.when(process.pid()).thenReturn(real.pid());
        Mockito.when(process.isAlive()).thenAnswer(call -> real.isAlive());
        Mockito.when(process.getInputStream()).thenReturn(real.getInputStream());
        Mockito.when(process.getErrorStream()).thenReturn(real.getErrorStream());
        Mockito.when(process.getOutputStream()).thenReturn(new FilterOutputStream(real.getOutputStream()) {
            @Override
            public void close() throws IOException {
                closedAfterStop.set(stopped.get());
                super.close();
            }
        });
        Mockito.when(owner.spawn(Mockito.any(ProcessExecutionRequest.class))).thenReturn(process);
        Mockito.doAnswer(call -> {
            real.destroy();
            Assertions.assertTrue(real.waitFor(2, TimeUnit.SECONDS));
            stopped.set(true);
            return null;
        }).when(owner).stopAndConfirm(Mockito.eq(process), Mockito.any());
        return new ManagedPeer(new AcpProcessLauncher(settings, new ObjectMapper(), owner), owner, process, real,
                closedAfterStop);
    }

    private record ManagedPeer(AcpProcessLauncher launcher, WorkerRunProcesses owner, Process process, Process real,
            AtomicBoolean closedAfterStop) implements AutoCloseable {
        @Override
        public void close() {
            if (real.isAlive()) {
                real.destroyForcibly();
            }
        }
    }

    private ProcessHandle liveHandle(long pid) {
        ProcessHandle handle = Mockito.mock(ProcessHandle.class);
        AtomicBoolean alive = new AtomicBoolean(true);
        Mockito.when(handle.pid()).thenReturn(pid);
        Mockito.when(handle.isAlive()).thenAnswer(invocation -> alive.get());
        Mockito.when(handle.destroy()).thenAnswer(invocation -> {
            alive.set(false);
            return true;
        });
        Mockito.when(handle.destroyForcibly()).thenAnswer(invocation -> {
            alive.set(false);
            return true;
        });
        return handle;
    }
}
