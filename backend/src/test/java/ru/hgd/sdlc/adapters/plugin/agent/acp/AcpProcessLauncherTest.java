package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    @Test
    void codexRunRejectsExternalHomeLinkBeforeCopyingAuth() throws Exception {
        Path workspace = Files.createDirectory(tempDir.resolve("run"));
        Path source = Files.createDirectory(tempDir.resolve("codex"));
        Files.writeString(source.resolve("auth.json"), "{}");
        Path external = Files.createDirectory(tempDir.resolve("external"));
        Files.createSymbolicLink(workspace.resolve(".codex-home"), external);
        var launcher = peer("codex", "true");
        var error = Assertions.assertThrows(AcpRuntimeException.class, () -> {
            var started = launcher.start("codex", workspace, UUID.randomUUID(), List.of(),
                    Map.of("CODEX_HOME", source.toString()), (Path) null);
            launcher.stop(started);
        });
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
        Assertions.assertFalse(Files.exists(external.resolve("auth.json")));
    }

    @ParameterizedTest
    @CsvSource({
            "qwen,QWEN_RUNTIME_DIR,.qwen/runtime",
            "gigacode,GIGACODE_RUNTIME_DIR,.gigacode/runtime",
            "gigacode,QWEN_RUNTIME_DIR,.gigacode/runtime"
    })
    void runSetsStorageOnTheAgentProcess(String agent, String variable, String relativePath) throws Exception {
        Path workspace = tempDir.resolve("run workspace");
        var launcher = peer(agent, "printf '%s' \"$" + variable + "\" > runtime-dir");
        var started = launcher.start(agent, workspace, UUID.randomUUID(), List.of(),
                Map.of(variable, "shared"), (Path) null);
        try {
            Assertions.assertEquals(workspace.resolve(relativePath).toString(), Files.readString(workspace.resolve("runtime-dir")));
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void claudeRunFiltersStorageAndProjectEnvForNewAndLoadedSessions() throws Exception {
        ObjectMapper json = new ObjectMapper();
        Path source = Files.createDirectory(tempDir.resolve("user profile"));
        String original = """
                {
                  "env": {
                    "CLAUDE_CONFIG_DIR": "/shared", "CLAUDE_SECURESTORAGE_CONFIG_DIR": "/other",
                    "CLAUDE_CODE_PROJECT_DIR_NAME": "shared", "ANTHROPIC_BASE_URL": "https://home.invalid",
                    "ANTHROPIC_AUTH_TOKEN": "fixture-only", "TEAM_SETTING": "keep"
                  },
                  "permissions": {"deny": ["Read"]}, "apiKeyHelper": "helper", "hooks": {"Stop": []}
                }
                """;
        Path settings = Files.writeString(source.resolve("settings.json"), original);
        Path workspace = tempDir.resolve("run workspace");
        Path project = Files.createDirectories(workspace.resolve(".claude"));
        Path projectSettings = Files.writeString(project.resolve("settings.json"), """
                {"env":{"ANTHROPIC_BASE_URL":"https://project.invalid"}}
                """);
        var launcher = peer("claude", "printf '%s\\n' \"$CLAUDE_CONFIG_DIR\" \"$CLAUDE_SECURESTORAGE_CONFIG_DIR\" > dirs");
        var started = launcher.start("claude", workspace, UUID.randomUUID(), List.of(),
                Map.of("CLAUDE_CONFIG_DIR", source.toString()), (Path) null);
        try {
            var connection = started.connection();
            String id = connection.newSession(workspace, Duration.ofSeconds(5)).sessionId();
            Files.writeString(project.resolve("settings.local.json"), """
                    {"env":{"ANTHROPIC_AUTH_TOKEN":"project-token"}}
                    """);
            connection.loadSession(workspace, id, Duration.ofSeconds(5));
            Assertions.assertEquals(List.of(workspace.resolve(".claude-profile").toString(), source.toString()),
                    Files.readAllLines(workspace.resolve("dirs")));
            var requests = Files.readAllLines(tempDir.resolve("peer/requests.jsonl"));
            Assertions.assertEquals(3, requests.size());
            String pointer = "/params/_meta/claudeCode/options/settings";
            var created = json.readTree(requests.get(1)).at(pointer);
            var loaded = json.readTree(requests.get(2)).at(pointer);
            Assertions.assertEquals(json.readTree("""
                    {"TEAM_SETTING":"keep","ANTHROPIC_AUTH_TOKEN":"fixture-only"}
                    """), created.get("env"));
            Assertions.assertEquals(json.readTree("""
                    {"TEAM_SETTING":"keep"}
                    """), loaded.get("env"));
            for (var sent : List.of(created, loaded)) {
                Assertions.assertEquals("Read", sent.at("/permissions/deny/0").asText());
                Assertions.assertEquals("helper", sent.path("apiKeyHelper").asText());
                Assertions.assertTrue(sent.at("/hooks/Stop").isArray());
            }
            Assertions.assertEquals(original, Files.readString(settings));
            Assertions.assertEquals("https://project.invalid",
                    json.readTree(projectSettings.toFile()).at("/env/ANTHROPIC_BASE_URL").asText());
            Assertions.assertFalse(Files.exists(workspace.resolve(".claude-profile/settings.json")));
            Assertions.assertFalse(started.command().contains("fixture-only"));
        } finally {
            launcher.stop(started);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\r\n"})
    void blankClaudeSettingsAreTreatedAsEmptyObjects(String blank) throws Exception {
        Path home = Files.createDirectories(tempDir.resolve("home/.claude"));
        String original = """
                {"env":{"TEAM_SETTING":"keep"},"permissions":{"deny":["Read"]}}
                """;
        Path userSettings = Files.writeString(home.resolve("settings.json"), original);
        Path workspace = tempDir.resolve("run");
        Path project = Files.createDirectories(workspace.resolve(".claude"));
        Path projectSettings = Files.writeString(project.resolve("settings.json"), blank);
        var launcher = peer("claude", "true");
        var started = launcher.start("claude", workspace, UUID.randomUUID(), List.of(),
                Map.of("CLAUDE_CONFIG_DIR", home.toString()), (Path) null);
        try {
            var connection = started.connection();
            String id = connection.newSession(workspace, Duration.ofSeconds(5)).sessionId();
            Files.writeString(userSettings, blank);
            connection.loadSession(workspace, id, Duration.ofSeconds(5));

            var requests = Files.readAllLines(tempDir.resolve("peer/requests.jsonl"));
            var json = new ObjectMapper();
            String pointer = "/params/_meta/claudeCode/options/settings";
            Assertions.assertEquals(json.readTree(original), json.readTree(requests.get(1)).at(pointer));
            Assertions.assertEquals(json.createObjectNode(), json.readTree(requests.get(2)).at(pointer));
            Assertions.assertEquals(blank, Files.readString(projectSettings));
            Assertions.assertEquals(blank, Files.readString(userSettings));
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void invalidClaudeSettingsDoNotExposeValuesOrSendUnfilteredSettings() throws Exception {
        Path home = Files.createDirectories(tempDir.resolve("home/.claude"));
        Files.writeString(home.resolve("settings.json"), "{\"env\":{\"TOKEN\":invalidSecretValue}}");
        Path workspace = tempDir.resolve("run");
        var launcher = peer("claude", "true");
        var started = launcher.start("claude", workspace, UUID.randomUUID(), List.of(),
                Map.of("CLAUDE_CONFIG_DIR", home.toString()), (Path) null);
        try {
            var failure = Assertions.assertThrows(AcpRuntimeException.class, () ->
                    started.connection().newSession(workspace, Duration.ofSeconds(5)));
            Assertions.assertEquals("ACP_SETTINGS_READ_FAILED", failure.getErrorCode());
            Assertions.assertFalse(failure.getMessage().contains("invalidSecretValue"));
            Assertions.assertEquals(1, Files.readAllLines(tempDir.resolve("peer/requests.jsonl")).size());
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void transientClaudeProcessKeepsItsOwnProfile() throws Exception {
        Path workspace = tempDir.resolve("probe");
        var launcher = peer("claude", "printf '%s' \"$CLAUDE_CONFIG_DIR\" > profile");
        var process = launcher.start("claude", workspace, UUID.randomUUID(), List.of(),
                Map.of("CLAUDE_CONFIG_DIR", "configured-profile"), Duration.ofSeconds(5));
        try {
            Assertions.assertEquals("configured-profile", Files.readString(workspace.resolve("profile")));
            process.connection().newSession(workspace, Duration.ofSeconds(5));
            String request = Files.readAllLines(tempDir.resolve("peer/requests.jsonl")).getLast();
            Assertions.assertFalse(new ObjectMapper().readTree(request).path("params").has("_meta"));
        } finally {
            launcher.stop(process);
        }
    }

    private AcpProcessLauncher peer(String agent, String setup) throws Exception {
        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand(agent))
                .thenReturn(setup + "; " + AcpShellFixture.command(tempDir.resolve("peer"), "ok"));
        return new AcpProcessLauncher(settings, new ObjectMapper());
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
