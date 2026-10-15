package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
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
    @Timeout(30)
    @EnabledOnOs(OS.WINDOWS)
    void windowsHandshakeUsesGitBashWithSystem32FirstInPath() throws Exception {
        // Bash selection reads the launcher's JVM environment, not its child overrides.
        var classpath = new LinkedHashSet<String>();
        for (String entry : System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            classpath.add(entry.replace('\\', '/'));
        }
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls) {
                for (var url : urls.getURLs()) {
                    classpath.add(Path.of(url.toURI()).toString().replace('\\', '/'));
                }
            }
        }
        Assertions.assertFalse(classpath.isEmpty(), "the Gradle test classpath must be available to the probe JVM");
        Path argsFile = tempDir.resolve("probe.args");
        Files.writeString(argsFile, "-cp\n\"" + String.join(File.pathSeparator, classpath) + "\"\n"
                + WindowsProbe.class.getName() + "\n\"" + tempDir.toString().replace('\\', '/') + "\"\n");
        Path system32 = Path.of(System.getenv("SystemRoot"), "System32");
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(), "@" + argsFile);
        builder.environment().put("Path", system32 + ";" + System.getenv("PATH"));
        Path output = tempDir.resolve("probe.log");
        builder.redirectErrorStream(true).redirectOutput(output.toFile());
        Process probe = builder.start();
        try {
            Assertions.assertTrue(probe.waitFor(20, TimeUnit.SECONDS), "probe must finish within its deadline");
            Assertions.assertEquals(0, probe.exitValue(), Files.readString(output));
        } finally {
            var processes = new java.util.ArrayList<>(probe.descendants().toList());
            processes.add(probe.toHandle());
            for (ProcessHandle process : processes) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.onExit().get(3, TimeUnit.SECONDS);
                }
            }
            AcpShellFixture.cleanup(tempDir.resolve("fixture"));
        }
    }

    public static class WindowsProbe {
        public static void main(String[] args) throws Exception {
            new AcpProcessLauncherTest().assertWindowsHandshake(Path.of(args[0]));
        }
    }

    private void assertWindowsHandshake(Path tempDir) throws Exception {
        Path fixture = tempDir.resolve("fixture");
        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(fixture, "success"));
        AcpProcessLauncher launcher = new AcpProcessLauncher(settings, new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
        Path system32 = Path.of(System.getenv("SystemRoot"), "System32");
        Assertions.assertNotEquals(system32.resolve("bash.exe"), Path.of(ProcessShells.bashExecutable()));
        AcpProcessLauncher.StartedAcpProcess started = null;
        try {
            Assertions.assertTrue(System.getenv("PATH").startsWith(system32.toString() + ";"));
            started = launcher.start("claude", tempDir.resolve("workspace"), UUID.randomUUID(), List.of(),
                    Map.of(), Duration.ofSeconds(5));
            var session = started.connection().newSession(tempDir.resolve("workspace"), Duration.ofSeconds(5));
            Assertions.assertEquals("fixture-session", session.sessionId());
            Assertions.assertEquals("fixture-model", session.models().currentModelId());
            String bash = Files.readString(fixture.resolve("bash.txt")).strip().replace('\\', '/');
            Assertions.assertTrue(bash.contains("/usr/bin/bash") || bash.contains("/Git/bin/bash"), bash);
            Assertions.assertEquals(2, Files.readAllLines(fixture.resolve("requests.jsonl")).size());
        } finally {
            launcher.stop(started);
            AcpShellFixture.cleanup(fixture);
        }
    }

    @Test
    void codexHomeInheritsOnlyAuthFromConfiguredSource() throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("source-home"));
        String auth = "{\"test_token\":\"fixture-only\"}";
        Files.writeString(source.resolve("auth.json"), auth);
        Files.writeString(source.resolve("config.toml"), "model = \"fixture\"\n");
        Path workspace = Files.createDirectory(tempDir.resolve("workspace"));
        ProcessBuilder builder = new ProcessBuilder("bash");
        builder.environment().put("CODEX_HOME", source.toString());
        AcpProcessLauncher launcher = new AcpProcessLauncher(Mockito.mock(SettingsService.class), new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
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
        AcpProcessLauncher launcher = new AcpProcessLauncher(settingsService, new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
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
                new AcpProcessLauncher(Mockito.mock(SettingsService.class), new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig()));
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
        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand("claude"))
                .thenReturn(AcpShellFixture.command(fixture, "silent"));
        AcpProcessLauncher launcher = new AcpProcessLauncher(settings, new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
        Path stderrDump = tempDir.resolve("agent.stderr.log");
        try {
            AcpRuntimeException ex = Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.start(
                    "claude", tempDir.resolve("workspace"), UUID.randomUUID(), List.of(), Map.of(),
                    stderrDump, Duration.ofSeconds(3)));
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
        AcpProcessLauncher launcher = new AcpProcessLauncher(settingsService, new ObjectMapper(), AgentTemplateLoaderTestSupport.fromApplicationConfig());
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
