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
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.support.AcpShellFixture;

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
    void codexHomeInheritsOnlyAuthFromConfiguredSource() throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("source-home"));
        String auth = "{\"test_token\":\"fixture-only\"}";
        Files.writeString(source.resolve("auth.json"), auth);
        Files.writeString(source.resolve("config.toml"), "model = \"fixture\"\n");
        Path workspace = Files.createDirectory(tempDir.resolve("workspace"));
        ProcessBuilder builder = new ProcessBuilder("bash");
        builder.environment().put("CODEX_HOME", source.toString());
        AcpProcessLauncher launcher = new AcpProcessLauncher(Mockito.mock(SettingsService.class), new ObjectMapper());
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void runKeepsLoginShellForEitherDiagnosticSetting(boolean login) throws Exception {
        Path workspace = Files.createDirectory(tempDir.resolve("ws"));
        var settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.isAgentLoginShellEnabled()).thenReturn(login);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                "if shopt -q login_shell; then echo login; else echo nonlogin; fi > shell-mode; "
                        + AcpShellFixture.command(tempDir.resolve("peer"), "ok"));
        var launcher = new AcpProcessLauncher(settings, new ObjectMapper());
        var started = launcher.start("qwen", workspace, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(5));
        try {
            Assertions.assertEquals("login", Files.readString(workspace.resolve("shell-mode")).strip());
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void codexRunHonorsHomeFromTheShellProfile() throws Exception {
        Path operator = Files.createDirectory(tempDir.resolve("operator-codex"));
        Files.writeString(operator.resolve("auth.json"), "fixture credentials");
        Files.writeString(operator.resolve("config.toml"), "operator settings");
        Path profile = Files.writeString(tempDir.resolve("profile"), "export CODEX_HOME=\"$FIXTURE_CODEX_HOME\"\n");
        Path workspace = Files.createDirectory(tempDir.resolve("ws"));
        var settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.isAgentLoginShellEnabled()).thenReturn(true);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("codex")).thenReturn(
                "printf '%s' \"$CODEX_HOME\" > effective; " + AcpShellFixture.command(tempDir.resolve("peer"), "ok"));
        var launcher = new AcpProcessLauncher(settings, new ObjectMapper());
        var started = launcher.start("codex", workspace, UUID.randomUUID(), List.of(),
                Map.of("BASH_ENV", profile.toString(), "FIXTURE_CODEX_HOME", operator.toString()), Duration.ofSeconds(5));
        try {
            Assertions.assertEquals(operator.toString(), Files.readString(workspace.resolve("effective")));
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    @Timeout(30)
    void handshakeTimeoutCapturesStderrAndStopsRealPeer() throws Exception {
        Path fixture = tempDir.resolve("fixture");
        SettingsService settings = Mockito.mock(SettingsService.class);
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
