package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

class AcpProcessLauncherTest {
    @TempDir
    Path tempDir;

    @Test
    void stopCapturesDescendantsBeforeClosingConnection() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpProcessLauncher launcher = new AcpProcessLauncher(settingsService, new ObjectMapper());
        Process process = Mockito.mock(Process.class);
        ProcessHandle parent = liveHandle(10L);
        ProcessHandle child = liveHandle(11L);
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(process.toHandle()).thenReturn(parent);
        Mockito.when(parent.descendants()).thenReturn(Stream.of(child));
        Mockito.doAnswer(invocation -> {
            Mockito.when(parent.descendants()).thenReturn(Stream.empty());
            return null;
        }).when(connection).close();

        launcher.stop(new AcpProcessLauncher.StartedAcpProcess("agent", process, connection));

        Mockito.verify(connection).close();
        Mockito.verify(child).destroy();
        Mockito.verify(parent).destroy();
    }

    @Test
    void runPathStartDelegatesWithDefaultHandshakeTimeout() {
        AcpProcessLauncher launcher = Mockito.spy(
                new AcpProcessLauncher(Mockito.mock(SettingsService.class), new ObjectMapper()));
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
    void handshakeTimeoutWritesStderrDumpAndKillsTree() throws Exception {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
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
