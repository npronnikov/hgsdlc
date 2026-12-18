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
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
        Mockito.doReturn(started).when(launcher).startRun(
                "claude", workspace, contextId, List.of(), Map.of(), stderrDump, Duration.ofSeconds(240));

        Assertions.assertSame(
                started,
                launcher.startRun("claude", workspace, contextId, List.of(), Map.of(), stderrDump));

        Mockito.verify(launcher).startRun(
                "claude", workspace, contextId, List.of(), Map.of(), stderrDump, Duration.ofSeconds(240));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void codexRunsShareOnlyTheOriginalAuthFile(boolean linked) throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("worker profile"));
        Path auth = source.resolve("auth.json");
        Path credential = linked ? tempDir.resolve("worker-auth.json") : auth;
        Files.writeString(credential, "{}");
        if (linked) {
            Files.createSymbolicLink(auth, credential);
        }
        Files.writeString(source.resolve("config.toml"), "model = \"fixture\"");
        var launcher = peer("codex", "printf '%s' \"$CODEX_HOME\" > profile", Map.of("CODEX_HOME", source.toString()));
        Path runA = tempDir.resolve("run-a");
        Path runB = tempDir.resolve("run-b");
        UUID idA = UUID.randomUUID();
        launcher.stop(launcher.startRun("codex", runA, idA, List.of(), Map.of(), null));
        launcher.stop(launcher.startRun("codex", runB, UUID.randomUUID(), List.of(), Map.of(), null));
        for (Path run : List.of(runA, runB)) {
            Path profile = run.resolve(".codex-home");
            Assertions.assertEquals(profile.toString(), Files.readString(run.resolve("profile")));
            Assertions.assertTrue(Files.isSymbolicLink(profile.resolve("auth.json")));
            Assertions.assertEquals(auth, Files.readSymbolicLink(profile.resolve("auth.json")));
            Assertions.assertTrue(Files.isSameFile(auth, profile.resolve("auth.json")));
            Assertions.assertFalse(Files.exists(profile.resolve("config.toml")));
        }

        String refreshed = "{\"fixture\":\"refreshed\"}";
        Path replacement = Files.writeString(source.resolve("replacement"), refreshed);
        Files.move(replacement, credential, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        Assertions.assertEquals(refreshed, Files.readString(runB.resolve(".codex-home/auth.json")));
        launcher.stop(launcher.startRun("codex", runA, idA, List.of(), Map.of(), null));
        Assertions.assertTrue(Files.isSameFile(auth, runA.resolve(".codex-home/auth.json")));
        Assertions.assertTrue(FileSystemUtils.deleteRecursively(runA));
        Assertions.assertEquals(refreshed, Files.readString(auth));
        Assertions.assertTrue(Files.isSameFile(auth, runB.resolve(".codex-home/auth.json")));

        Path chat = tempDir.resolve("chat");
        launcher.stop(launcher.startTransient("codex", chat, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(5)));
        Path copy = chat.resolve(".codex-home/auth.json");
        Assertions.assertEquals(refreshed, Files.readString(copy));
        Assertions.assertFalse(Files.isSymbolicLink(copy));
        Assertions.assertFalse(Files.isSameFile(auth, copy));
    }

    @Test
    void codexRunWithoutAuthFileKeepsEnvironmentAndDoesNotCreateDanglingLink() throws Exception {
        Path workspace = tempDir.resolve("run");
        var launcher = peer("codex", "[[ \"$OPENAI_API_KEY\" == fixture-key ]] && printf '%s' \"$MCP_SETTING\" > env",
                Map.of("CODEX_HOME", tempDir.resolve("empty").toString(), "OPENAI_API_KEY", "fixture-key"));
        launcher.stop(launcher.startRun("codex", workspace, UUID.randomUUID(), List.of(),
                Map.of("MCP_SETTING", "fixture-mcp"), null));
        Assertions.assertFalse(Files.exists(workspace.resolve(".codex-home/auth.json"), LinkOption.NOFOLLOW_LINKS));
        Assertions.assertEquals("fixture-mcp", Files.readString(workspace.resolve("env")));
    }

    @Test
    void codexRunRejectsExternalHomeLinkBeforePreparingAuth() throws Exception {
        Path workspace = Files.createDirectory(tempDir.resolve("run"));
        Path source = Files.createDirectory(tempDir.resolve("codex"));
        Files.writeString(source.resolve("auth.json"), "{}");
        Path external = Files.createDirectory(tempDir.resolve("external"));
        Files.createSymbolicLink(workspace.resolve(".codex-home"), external);
        var launcher = peer("codex", "true", Map.of("CODEX_HOME", source.toString()));
        var error = Assertions.assertThrows(AcpRuntimeException.class, () -> {
            var started = launcher.startRun("codex", workspace, UUID.randomUUID(), List.of(), Map.of(), null);
            launcher.stop(started);
        });
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
        Assertions.assertFalse(Files.exists(external.resolve("auth.json")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"file", "foreign", "dangling", "inside"})
    void codexRunRejectsUnexpectedAuthFile(String kind) throws Exception {
        Path workspace = tempDir.resolve("run");
        Path target = Files.createDirectories(workspace.resolve(".codex-home")).resolve("auth.json");
        Path source = kind.equals("inside")
                ? Files.createSymbolicLink(tempDir.resolve("alias"), Files.createDirectory(workspace.resolve("inside")))
                : Files.createDirectory(tempDir.resolve("codex"));
        Path auth = Files.writeString(source.resolve("auth.json"), "{}");
        switch (kind) {
            case "file" -> Files.writeString(target, "unexpected");
            case "foreign" -> Files.createSymbolicLink(target, Files.writeString(tempDir.resolve("other"), "{}"));
            case "dangling" -> {
                Files.createSymbolicLink(target, auth);
                Files.delete(auth);
            }
        }
        var launcher = peer("codex", "true", Map.of("CODEX_HOME", source.toString()));
        var error = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.stop(launcher.startRun("codex", workspace, UUID.randomUUID(), List.of(), Map.of(), null)));
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
        Assertions.assertFalse(Files.exists(tempDir.resolve("peer/pid.txt")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void posixRunKeepsUnrelatedCaseSensitiveMcpVariables() throws Exception {
        Path root = tempDir.resolve("run");
        var launcher = peer("qwen", "printf '%s' \"$home\" > value");
        launcher.stop(launcher.startRun("qwen", root, UUID.randomUUID(), List.of(), Map.of("home", "unrelated"), null));
        Assertions.assertEquals("unrelated", Files.readString(root.resolve("value")));
    }

    @ParameterizedTest
    @CsvSource({"codex,HOME", "codex,CODEX_HOME", "claude,CLAUDE_CONFIG_DIR",
            "claude,CLAUDE_SECURESTORAGE_CONFIG_DIR", "qwen,QWEN_HOME", "gigacode,GIGACODE_HOME"})
    void runRejectsProfileOverridesFromMcp(String agent, String key) throws Exception {
        var launcher = peer(agent, "true", Map.of("CODEX_HOME", tempDir.resolve("codex").toString()));
        String override = tempDir.resolve("private-fixture").toString();
        var error = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.stop(launcher.startRun(agent, tempDir.resolve("run"), UUID.randomUUID(), List.of(),
                        Map.of(key, override), null)));
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
        Assertions.assertFalse(error.getMessage().contains("private-fixture"));
        Assertions.assertFalse(Files.exists(tempDir.resolve("peer/pid.txt")));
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
        var started = launcher.startRun(agent, workspace, UUID.randomUUID(), List.of(),
                Map.of(variable, "shared"), null);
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
        var launcher = peer("claude", "printf '%s\\n' \"$CLAUDE_CONFIG_DIR\" \"$CLAUDE_SECURESTORAGE_CONFIG_DIR\" > dirs",
                Map.of("CLAUDE_CONFIG_DIR", source.toString()));
        var started = launcher.startRun("claude", workspace, UUID.randomUUID(), List.of(), Map.of(), null);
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
    @CsvSource({"true,''", "false,explicit-storage"})
    void claudeProjectKeysWinOnNewAndLoad(boolean emptyEnv, String secureStorage) throws Exception {
        var json = new ObjectMapper();
        Path home = Files.createDirectory(tempDir.resolve("worker"));
        var user = json.createObjectNode().put("model", "user-model").put("apiKeyHelper", "user-helper");
        if (emptyEnv) {
            user.putObject("env");
        }
        Files.writeString(home.resolve("settings.json"), user.toString());
        Path workspace = tempDir.resolve("run");
        Path project = Files.createDirectories(workspace.resolve(".claude"));
        Path settings = Files.writeString(project.resolve("settings.json"), "{\"model\":\"project\"}");
        Files.writeString(project.resolve("settings.local.json"), "{\"apiKeyHelper\":\"local-helper\"}");
        var launcher = peer("claude", "printf '%s' \"${CLAUDE_SECURESTORAGE_CONFIG_DIR-unset}\" > storage",
                Map.of("CLAUDE_CONFIG_DIR", home.toString(), "CLAUDE_SECURESTORAGE_CONFIG_DIR", secureStorage));
        var started = launcher.startRun("claude", workspace, UUID.randomUUID(), List.of(), Map.of(), null);
        try {
            var connection = started.connection();
            String id = connection.newSession(workspace, Duration.ofSeconds(5)).sessionId();
            Files.writeString(settings, "{}");
            connection.loadSession(workspace, id, Duration.ofSeconds(5));

            var requests = Files.readAllLines(tempDir.resolve("peer/requests.jsonl"));
            String pointer = "/params/_meta/claudeCode/options/settings";
            var created = json.readTree(requests.get(1)).at(pointer);
            var loaded = json.readTree(requests.get(2)).at(pointer);
            Assertions.assertFalse(created.has("model"));
            Assertions.assertFalse(created.has("apiKeyHelper"));
            Assertions.assertEquals("user-model", loaded.path("model").asText());
            Assertions.assertFalse(loaded.has("apiKeyHelper"));
            Assertions.assertEquals(secureStorage, Files.readString(workspace.resolve("storage")));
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
        var launcher = peer("claude", "true", Map.of("CLAUDE_CONFIG_DIR", home.toString()));
        var started = launcher.startRun("claude", workspace, UUID.randomUUID(), List.of(), Map.of(), null);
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
        var launcher = peer("claude", "true", Map.of("CLAUDE_CONFIG_DIR", home.toString()));
        var failure = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.startRun("claude", workspace, UUID.randomUUID(), List.of(), Map.of(), null));
        Assertions.assertEquals("ACP_SETTINGS_READ_FAILED", failure.getErrorCode());
        Assertions.assertFalse(failure.getMessage().contains("invalidSecretValue"));
        Assertions.assertFalse(Files.exists(tempDir.resolve("peer/requests.jsonl")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void claudeRestoresLoginAndOnlyProjectsDefaultModeBeforeHandshake(boolean mcpLogin) throws Exception {
        Path home = Files.createDirectory(tempDir.resolve("home"));
        Path settings = Files.createDirectory(home.resolve(".claude")).resolve("settings.json");
        if (mcpLogin) Files.writeString(home.resolve(".claude/.credentials.json"), "{\"mcpOAuth\":{}}");
        Files.writeString(home.resolve(".claude.json"), """
                {"primaryApiKey":"fixture-managed","projects":{"private":{}}}
                """);
        Files.writeString(settings, """
                {"permissions":{"defaultMode":"plan","deny":["Read"]},"env":{"TEAM":"private"}}
                """);
        Path root = tempDir.resolve("run");
        var launcher = peer("claude", """
                if [ "$ANTHROPIC_API_KEY" = fixture-managed ]; then touch managed; fi
                """.stripTrailing(), Map.of("HOME", home.toString()));
        var started = launcher.startRun("claude", root, UUID.randomUUID(), List.of(), Map.of(), null);
        try {
            started.connection().newSession(root, Duration.ofSeconds(5));
            Assertions.assertTrue(Files.exists(root.resolve("managed")));
            Assertions.assertEquals("{\"permissions\":{\"defaultMode\":\"plan\"}}",
                    Files.readString(root.resolve(".claude-profile/settings.json")));
            Assertions.assertFalse(Files.exists(root.resolve(".claude-profile/.claude.json")));
            Assertions.assertFalse(Files.readString(tempDir.resolve("peer/requests.jsonl")).contains("fixture-managed"));
        } finally {
            launcher.stop(started);
        }
        Files.delete(settings);
        Files.delete(root.resolve("managed"));
        launcher.stop(launcher.startRun("claude", root, UUID.randomUUID(), List.of(),
                Map.of("ANTHROPIC_AUTH_TOKEN", "explicit"), null));
        Assertions.assertFalse(Files.exists(root.resolve(".claude-profile/settings.json")));
        Assertions.assertFalse(Files.exists(root.resolve("managed")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"oauth", "helper", "project", "worker"})
    void claudeNeverOverridesConfiguredAuthorization(String auth) throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("profile"));
        Path root = tempDir.resolve("run");
        Files.writeString(source.resolve(".claude.json"), "{\"primaryApiKey\":\"fixture-managed\"}");
        var environment = new java.util.HashMap<>(Map.of("CLAUDE_CONFIG_DIR", source.toString()));
        switch (auth) {
            case "oauth" -> Files.writeString(source.resolve(".credentials.json"), "{\"claudeAiOauth\":{}}");
            case "helper" -> Files.writeString(source.resolve("settings.json"), "{\"apiKeyHelper\":\"helper\"}");
            case "worker" -> environment.put("ANTHROPIC_API_KEY", "explicit");
            case "project" -> Files.writeString(Files.createDirectories(root.resolve(".claude")).resolve("settings.local.json"),
                    "{\"env\":{\"ANTHROPIC_AUTH_TOKEN\":\"explicit\"}}");
        }
        var launcher = peer("claude", "if [ \"$ANTHROPIC_API_KEY\" = fixture-managed ]; then touch managed; fi", environment);
        launcher.stop(launcher.startRun("claude", root, UUID.randomUUID(), List.of(), Map.of(), null));
        Assertions.assertFalse(Files.exists(root.resolve("managed")));
    }

    @Test
    void transientClaudeProcessKeepsItsOwnProfile() throws Exception {
        Path workspace = tempDir.resolve("probe");
        var launcher = peer("claude", "printf '%s' \"$CLAUDE_CONFIG_DIR\" > profile");
        var process = launcher.startTransient("claude", workspace, UUID.randomUUID(), List.of(),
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

    @Test
    void openCodePreservesSharedProfileAndMarksBeforeNewEvenWithApiKey() throws Exception {
        Path root = tempDir.resolve("run");
        String setup = "printf '%s' \"$OPENCODE_DB\" > database";
        var profile = Map.of("OPENCODE_DB", tempDir.resolve("shared.db").toString(),
                "HGSDLC_OPENCODE_RUN_DB", "false", "OPENAI_API_KEY", "synthetic");
        var launcher = peer("opencode", setup, profile);
        var started = launcher.startRun("opencode", root, UUID.randomUUID(), List.of(), Map.of(), null);
        Path marker;
        try (var markers = Files.newDirectoryStream(root, ".opencode-shared-*")) {
            marker = markers.iterator().next();
            Assertions.assertThrows(AcpRuntimeException.class,
                    () -> started.connection().newSession(root, Duration.ofSeconds(2)));
        } finally {
            launcher.stop(started);
        }
        Assertions.assertEquals(profile.get("OPENCODE_DB"), Files.readString(root.resolve("database")));
        Assertions.assertEquals(0, Files.size(marker));
        Assertions.assertFalse(Files.exists(root.resolve(".opencode-run")));
        var requests = Files.readAllLines(tempDir.resolve("peer/requests.jsonl"));
        Assertions.assertEquals(2, requests.size());
        Assertions.assertTrue(requests.get(1).contains("session/new"));

        var switched = peer("opencode", setup, Map.of("OPENCODE_DB", profile.get("OPENCODE_DB"),
                "HGSDLC_OPENCODE_RUN_DB", "true"));
        switched.stop(switched.startRun("opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
        var changed = peer("opencode", setup, Map.of("OPENCODE_DB", tempDir.resolve("another.db").toString()));
        Assertions.assertThrows(AcpRuntimeException.class, () -> changed.startRun(
                "opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
        Assertions.assertThrows(AcpRuntimeException.class, () -> changed.startOpenCodeCleanup(
                tempDir.resolve("neutral"), UUID.randomUUID(), marker.getFileName().toString().substring(".opencode-shared-".length()),
                Duration.ofSeconds(2)));
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun("opencode", root,
                UUID.randomUUID(), List.of(), Map.of("OPENCODE_DB", "injected"), null));
        Files.delete(marker);
        Files.createSymbolicLink(marker, Files.createFile(tempDir.resolve("other")));
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(
                "opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
    }

    @Test
    void openCodeDatabaseOptInSticksToRunAndRejectsSidecarLinks() throws Exception {
        Path root = tempDir.resolve("run");
        Path database = root.resolve(".opencode-run/opencode.db");
        for (String local : List.of("true", "false")) {
            var launcher = peer("opencode", "printf '%s' \"$OPENCODE_DB\" > database",
                    Map.of("HGSDLC_OPENCODE_RUN_DB", local, "OPENCODE_DB", ""));
            launcher.stop(launcher.startRun("opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
            Assertions.assertEquals(database.toString(), Files.readString(root.resolve("database")));
            try (var entries = Files.newDirectoryStream(root, ".opencode-shared-*")) {
                Assertions.assertFalse(entries.iterator().hasNext());
            }
        }
        var conflict = peer("opencode", "true", Map.of("OPENCODE_DB", tempDir.resolve("global").toString()));
        Assertions.assertThrows(AcpRuntimeException.class, () -> conflict.startRun(
                "opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
        Files.createSymbolicLink(Path.of(database + "-wal"), tempDir.resolve("external"));
        var launcher = peer("opencode", "true", Map.of("OPENCODE_DB", ""));
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(
                "opencode", root, UUID.randomUUID(), List.of(), Map.of(), null));
    }

    @Test
    void openCodeWithoutDeleteCapabilityStopsBeforeCreatingSession() throws Exception {
        var launcher = peer("opencode", "true", Map.of("HGSDLC_OPENCODE_RUN_DB", "false", "OPENCODE_DB", ""));
        var script = tempDir.resolve("peer/agent.sh");
        Files.writeString(script, Files.readString(script).replace("\"delete\":{}", "\"delete\":false"));
        var error = Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(
                "opencode", tempDir.resolve("run"), UUID.randomUUID(), List.of(), Map.of(), null));
        Assertions.assertEquals("ACP_COMPLETION_UNSUPPORTED", error.getErrorCode());
        AcpShellFixture.assertStopped(tempDir.resolve("peer"));
        Assertions.assertEquals(1, Files.readAllLines(tempDir.resolve("peer/requests.jsonl")).size());
        var transientRoot = tempDir.resolve("transient");
        launcher.stop(launcher.startTransient("opencode", transientRoot, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(5)));
        try (var markers = Files.newDirectoryStream(transientRoot, ".opencode-shared-*")) {
            Assertions.assertFalse(markers.iterator().hasNext());
        }
    }

    private AcpProcessLauncher peer(String agent, String setup) throws Exception {
        return peer(agent, setup, Map.of());
    }

    private AcpProcessLauncher peer(String agent, String setup, Map<String, String> workerEnv) throws Exception {
        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getRuntimeAgentLaunchCommand(agent))
                .thenReturn(setup + "; " + AcpShellFixture.command(tempDir.resolve("peer"),
                        "opencode".equals(agent) ? "opencode-lost-new" : "prompt-ok"));
        var launcher = Mockito.spy(new AcpProcessLauncher(settings, new ObjectMapper()));
        Mockito.doAnswer(call -> {
            var builder = (ProcessBuilder) call.callRealMethod();
            builder.environment().keySet().removeIf(key -> key.startsWith("CLAUDE_") || key.startsWith("ANTHROPIC_"));
            builder.environment().put("HOME", tempDir.resolve("test-home").toString());
            builder.environment().putAll(workerEnv);
            return builder;
        }).when(launcher).newProcessBuilder(Mockito.anyString());
        return launcher;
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
            AcpRuntimeException ex = Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(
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
                () -> launcher.startRun(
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
            var started = peer.launcher.startTransient("claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(2));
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
            var failure = Assertions.assertThrows(AcpRuntimeException.class, () -> peer.launcher.startRun(
                    "claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), stderrDump, Duration.ofSeconds(2)));

            Assertions.assertEquals("ACP_REQUEST_FAILED", failure.getErrorCode());
            Assertions.assertTrue(Files.readString(stderrDump).contains("fixture-started"));
            Assertions.assertTrue(peer.closedAfterStop.get());
            Mockito.verify(peer.owner).stopAndConfirm(peer.process, Duration.ofSeconds(10));
            Mockito.verify(peer.process, Mockito.never()).destroy();
        }
    }

    @Test
    @Timeout(10)
    void deferredCleanupWaitsForProofAndRetriesWithoutClosingTransportEarly() throws Exception {
        try (var peer = managedPeer("ready")) {
            var stopped = new AtomicBoolean();
            Mockito.doAnswer(call -> {
                if (stopped.get()) {
                    peer.real.destroy();
                    Assertions.assertTrue(peer.real.waitFor(2, TimeUnit.SECONDS));
                    return null;
                }
                throw new IOException("missing exit proof");
            }).when(peer.owner).stopAndConfirm(Mockito.eq(peer.process), Mockito.any());
            var started = peer.launcher.startTransient("claude", tempDir, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(2));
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

            var failure = Assertions.assertThrows(AcpRuntimeException.class, () -> peer.launcher.startTransient(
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
        SettingsService settings = Mockito.mock(SettingsService.class);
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
