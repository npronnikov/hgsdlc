package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerGitSsh;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

class AcpProcessLauncherTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "HGSDLC_ENV_CANARY", matches = "synthetic-only")
    void directAndManagedLaunchWithJvmCanary() throws Exception {
        Assertions.assertTrue("synthetic-only".equals(System.getenv("HGSDLC_ENV_CANARY")));
        var settings = Mockito.mock(AcpProcessSettings.class);
        var owner = Mockito.mock(WorkerRunProcesses.class);
        Mockito.when(owner.activities()).thenReturn(new RunActivityRegistry());
        Mockito.when(owner.spawn(Mockito.any())).thenAnswer(call -> {
            ProcessExecutionRequest request = call.getArgument(0);
            Assertions.assertFalse(request.environment().containsKey("HGSDLC_ENV_CANARY"));
            Assertions.assertFalse(request.environment().containsKey("HGSDLC_SUPERVISOR_NONCE"));
            Assertions.assertEquals(tempDir.toString(), request.environment().get("HGSDLC_ACP_WORKSPACE_ROOT"));
            throw new IllegalStateException("checked");
        });
        String check = """
                test -z "${HGSDLC_ENV_CANARY+x}" || exit 41
                test -z "${HGSDLC_SUPERVISOR_NONCE+x}" || exit 42
                test -n "$HGSDLC_ACP_WORKSPACE_ROOT" || exit 43
                test "$PWD" -ef "$HGSDLC_ACP_WORKSPACE_ROOT" || exit 44
                /bin/sh -c 'test -z "${HGSDLC_ENV_CANARY+x}" && test -z "${HGSDLC_SUPERVISOR_NONCE+x}"' || exit 45
                """;
        var direct = Mockito.spy(new AcpProcessLauncher(settings, new ObjectMapper()));
        var childBuilder = new AtomicReference<ProcessBuilder>();
        Mockito.doAnswer(call -> {
            var builder = (ProcessBuilder) call.callRealMethod();
            builder.environment().put("UNRELATED_HOST_SETTING", "synthetic-only");
            childBuilder.set(builder);
            return builder;
        }).when(direct).newProcessBuilder(Mockito.anyString());
        var managed = new AcpProcessLauncher(settings, new ObjectMapper(), owner);
        Assertions.assertAll(
                () -> {
                    var child = direct.startDiagnostic(check, "fixture", tempDir, Map.of());
                    try {
                        Assertions.assertFalse(childBuilder.get().environment().containsKey("UNRELATED_HOST_SETTING"));
                        Assertions.assertFalse(childBuilder.get().environment().containsKey("HGSDLC_ENV_CANARY"));
                        Assertions.assertTrue(child.process().waitFor(5, TimeUnit.SECONDS));
                        Assertions.assertEquals(0, child.process().exitValue());
                    } finally {
                        direct.stop(child);
                    }
                },
                () -> Assertions.assertEquals("checked", Assertions.assertThrows(IllegalStateException.class,
                        () -> managed.startDiagnostic(check, "fixture", tempDir, Map.of())).getMessage()));
    }

    private static final String RECORD_CODEX_ENV = """
                printf '%s\\n' "$CODEX_HOME" "$HGSDLC_ACP_RUN_ID" "$HGSDLC_ACP_WORKSPACE_ROOT" > profile
                """.strip();

    @TempDir
    Path tempDir;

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

        var order = Mockito.inOrder(child, parent, connection);
        order.verify(child).destroy();
        order.verify(parent).destroy();
        order.verify(connection).close();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void localLoginProfileCanExportSettingsAfterHostFiltering() throws Exception {
        var home = Files.createDirectory(tempDir.resolve("login"));
        Files.writeString(home.resolve(".bash_profile"), "export LOGIN_TEST_MARKER=visible\n");
        var launcher = peer("qwen", """
                [[ "$LOGIN_TEST_MARKER" == visible && -z ${HGSDLC_ENV_CANARY+x} ]] || exit 11
                [[ "$PWD" -ef "$HGSDLC_ACP_WORKSPACE_ROOT" ]] || exit 12
                """.strip(), Map.of("HOME", home.toString()));
        launcher.stop(launcher.startRun("qwen", tempDir.resolve("run"), UUID.randomUUID(), null));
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
        Mockito.doReturn(started).when(launcher).startRun(
                "claude", workspace, contextId, stderrDump, Duration.ofSeconds(240));

        Assertions.assertSame(
                started,
                launcher.startRun("claude", workspace, contextId, stderrDump));

        Mockito.verify(launcher).startRun(
                "claude", workspace, contextId, stderrDump, Duration.ofSeconds(240));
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
        var launcher = peer("codex", RECORD_CODEX_ENV, Map.of("CODEX_HOME", source.toString()));
        Path runA = tempDir.resolve("run-a");
        Path runB = tempDir.resolve("run-b");
        UUID idA = UUID.randomUUID();
        for (Path run : List.of(runA, runB)) {
            UUID id = run.equals(runA) ? idA : UUID.randomUUID();
            launcher.stop(launcher.startRun("codex", run, id, null));
            Path profile = run.resolve(".codex-home");
            Assertions.assertEquals(List.of(profile.toString(), id.toString(), run.toString()),
                    Files.readAllLines(run.resolve("profile")));
            Assertions.assertTrue(Files.isSymbolicLink(profile.resolve("auth.json")));
            Assertions.assertEquals(auth, Files.readSymbolicLink(profile.resolve("auth.json")));
            Assertions.assertTrue(Files.isSameFile(auth, profile.resolve("auth.json")));
            Assertions.assertFalse(Files.exists(profile.resolve("config.toml")));
        }

        String refreshed = "{\"fixture\":\"refreshed\"}";
        Path replacement = Files.writeString(source.resolve("replacement"), refreshed);
        Files.move(replacement, credential, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        Assertions.assertEquals(refreshed, Files.readString(runB.resolve(".codex-home/auth.json")));
        launcher.stop(launcher.startRun("codex", runA, idA, null));
        Assertions.assertTrue(Files.isSameFile(auth, runA.resolve(".codex-home/auth.json")));
        Assertions.assertTrue(FileSystemUtils.deleteRecursively(runA));
        Assertions.assertEquals(refreshed, Files.readString(auth));
        Assertions.assertTrue(Files.isSameFile(auth, runB.resolve(".codex-home/auth.json")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transientCodexCopiesOnlyAuthFromItsEffectiveHome(boolean explicitHome) throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("source"));
        Path auth = Files.writeString(source.resolve("auth.json"), "{}");
        Files.writeString(source.resolve("config.toml"), "model = \"fixture\"");
        var configured = Map.of("CODEX_HOME", source.toString());
        var launcher = peer("codex", RECORD_CODEX_ENV,
                explicitHome ? Map.of("CODEX_HOME", tempDir.resolve("unused").toString()) : configured);
        Path chat = tempDir.resolve("chat");
        UUID context = UUID.randomUUID();
        launcher.stop(launcher.startTransient("codex", chat, context,
                explicitHome ? configured : Map.of(), Duration.ofSeconds(5)));
        Path home = chat.resolve(".codex-home");
        Assertions.assertEquals(List.of(home.toString(), context.toString(), chat.toString()),
                Files.readAllLines(chat.resolve("profile")));
        Assertions.assertFalse(Files.exists(home.resolve("config.toml")));
        Path copy = home.resolve("auth.json");
        Assertions.assertEquals("{}", Files.readString(copy));
        Assertions.assertFalse(Files.isSymbolicLink(copy));
        Assertions.assertFalse(Files.isSameFile(auth, copy));
    }

    @Test
    void sequentialLocalRunsUseOnlyTheSelectedAgentSettingsOnTheSameWorker() throws Exception {
        Path home = Files.createDirectory(tempDir.resolve("worker home"));
        Path qwen = tempDir.resolve("qwen run");
        Path codex = tempDir.resolve("codex run");
        Files.createDirectories(qwen.resolve(".qwen"));
        Files.createDirectories(codex.resolve(".codex"));
        Files.writeString(qwen.resolve(".qwen/settings.json"), "{\"model\":\"qwen-marker\"}");
        Files.writeString(codex.resolve(".codex/settings.json"), "{\"model\":\"codex-marker\"}");

        String checkQwen = """
                [[ "$QWEN_HOME" -ef .qwen/runtime/profile ]] || exit 11
                [[ "$QWEN_RUNTIME_DIR" -ef .qwen/runtime ]] || exit 12
                [[ ! -e "$QWEN_HOME/settings.json" ]] || exit 13
                [[ "$(<.qwen/settings.json)" == *qwen-marker* ]] || exit 14
                [[ "$(<.qwen/settings.json)" != *codex-marker* && "$CODEX_CONFIG" != *codex-marker* ]] || exit 15
                """.strip();
        String checkCodex = """
                [[ "$CODEX_HOME" -ef .codex-home ]] || exit 21
                [[ "$CODEX_CONFIG" == *codex-marker* ]] || exit 22
                [[ "$CODEX_CONFIG" != *qwen-marker* && ! -e .qwen/settings.json ]] || exit 23
                """.strip();
        var worker = Map.of("HOME", home.toString(), "CODEX_HOME", home.resolve(".codex").toString(),
                "CODEX_CONFIG", "{}");
        var launcher = peer(Map.of("qwen", checkQwen, "codex", checkCodex), worker);
        Map<String, String> before = Map.copyOf(System.getenv());
        launcher.stop(launcher.startRun("qwen", qwen, UUID.randomUUID(), null));
        Assertions.assertTrue(before.equals(System.getenv()), "Qwen changed the JVM environment");
        launcher.stop(launcher.startRun("codex", codex, UUID.randomUUID(), null));
        Assertions.assertTrue(before.equals(System.getenv()), "Codex changed the JVM environment");
    }

    @Test
    void codexProfileRunKeepsGatewayAndManagedDefaultsInPrivateHome() throws Exception {
        Path root = tempDir.resolve("run");
        Path storage = Files.createDirectories(root.resolve(".codex-home"));
        Files.writeString(storage.resolve("config.toml"), "[features]\nmulti_agent = true\nmodel = \"stale\"\n");
        Files.writeString(tempDir.resolve("key"), "fixture-private-marker");
        Path yaml = Files.writeString(tempDir.resolve("profile.yaml"), """
                codex:
                  connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: fixture-model}
                  settings: {mcp_optional_startup_grace_ms: 5000}
                """);
        var profile = AgentProfileLoader.load(yaml.toString(), "profile", true);
        var settings = profile.settings("codex").toString();
        Files.writeString(Files.createDirectory(root.resolve(".codex")).resolve("settings.json"), settings);
        var cli = fixtureCli("""
                [[ ! "$CODEX_HOME" -ef .codex-home ]] || exit 1
                printf '%s %s %s\\n' "$CODEX_API_KEY" "$CODEX_HOME" "https://example.org" >&2
                cat "$CODEX_HOME/config.toml" > observed-config
                printf '%s' "$CODEX_CONFIG" > observed-settings
                """);
        var launcher = peerWithCommands(Map.of("codex", cli.toString()), Map.of(), profile);
        var process = launcher.startRun("codex", root, UUID.randomUUID(), null);
        try {
            Assertions.assertEquals(settings, Files.readString(root.resolve("observed-settings")));
            var tail = process.connection().takeStderrTail();
            Assertions.assertTrue(tail.contains("[REDACTED]"));
            Assertions.assertFalse(tail.contains("fixture-private-marker"));
            Assertions.assertFalse(tail.contains("https://example.org"));
            Assertions.assertFalse(tail.contains("agent-home-"));
            var observed = Files.readString(root.resolve("observed-config"));
            Assertions.assertTrue(observed.contains("[features]") && observed.contains("multi_agent = true"));
            Assertions.assertTrue(observed.contains("https://example.org") && !observed.contains("stale"));
        } finally {
            launcher.stop(process);
        }
    }

    @Test
    void codexRunAppliesOnlyRuntimeConfigAndKeepsAgentDefaults() throws Exception {
        Path root = tempDir.resolve("run");
        Path project = Files.createDirectories(root.resolve(".codex"));
        Path profile = Files.createDirectories(root.resolve(".codex-home"));
        Path defaults = Files.writeString(profile.resolve("config.toml"), "[features]\nmulti_agent = true\n");
        Files.writeString(project.resolve("config.toml"), "model = \"stale\"");
        Path settings = Files.writeString(project.resolve("settings.json"), "{\"model\":\"runtime\"}");
        var launcher = peer("codex", "printf '%s' \"$CODEX_CONFIG\" > config",
                Map.of("CODEX_CONFIG", "{\"model\":\"home\"}", "CODEX_HOME", tempDir.resolve("worker").toString()));
        UUID id = UUID.randomUUID();
        launcher.stop(launcher.startRun("codex", root, id, null));
        Assertions.assertEquals("{\"model\":\"runtime\",\"mcp_optional_startup_grace_ms\":0}",
                Files.readString(root.resolve("config")));
        Assertions.assertFalse(Files.exists(project.resolve("config.toml")));
        Assertions.assertEquals("[features]\nmulti_agent = true\n", Files.readString(defaults));
        Files.delete(settings);
        launcher.stop(launcher.startRun("codex", root, id, null));
        Assertions.assertEquals("{\"mcp_optional_startup_grace_ms\":0}", Files.readString(root.resolve("config")));
        Files.writeString(settings, "{\"mcp_optional_startup_grace_ms\":5000}");
        launcher.stop(launcher.startRun("codex", root, id, null));
        Assertions.assertEquals(Files.readString(settings), Files.readString(root.resolve("config")));
        Files.writeString(settings, "{\"env\":{\"OPENAI_API_KEY\":\"fixture-only\"}}");
        var failure = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.startRun("codex", root, id, null));
        Assertions.assertEquals("ACP_SETTINGS_READ_FAILED", failure.getErrorCode());
        Assertions.assertFalse(failure.getMessage().contains("fixture-only"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-file", "logout", "missing-profile"})
    void codexRunWithoutAuthFileDropsHostSecretsAndDoesNotCreateDanglingLink(String scenario) throws Exception {
        Path workspace = tempDir.resolve("run");
        Path source = tempDir.resolve("worker");
        UUID id = UUID.randomUUID();
        var launcher = peer("codex", "[[ -z \"${OPENAI_API_KEY+x}${WORKER_SETTING+x}\" ]] || exit 6",
                Map.of("CODEX_HOME", source.toString(), "OPENAI_API_KEY", "fixture-key", "WORKER_SETTING", "fixture-worker"));
        if (!scenario.equals("no-file")) {
            Path auth = Files.writeString(Files.createDirectory(source).resolve("auth.json"), "{}");
            launcher.stop(launcher.startRun("codex", workspace, id, null));
            Assertions.assertTrue(Files.isSymbolicLink(workspace.resolve(".codex-home/auth.json")));
            Files.delete(auth);
            if (scenario.equals("missing-profile")) Files.delete(source);
        }
        launcher.stop(launcher.startRun("codex", workspace, id, null));
        Assertions.assertFalse(Files.exists(workspace.resolve(".codex-home/auth.json"), LinkOption.NOFOLLOW_LINKS));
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
            var started = launcher.startRun("codex", workspace, UUID.randomUUID(), null);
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
                Files.createSymbolicLink(target, tempDir.resolve("other"));
                Files.delete(auth);
            }
        }
        var launcher = peer("codex", "true", Map.of("CODEX_HOME", source.toString()));
        var error = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.stop(launcher.startRun("codex", workspace, UUID.randomUUID(), null)));
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
        Assertions.assertFalse(Files.exists(tempDir.resolve("peer/pid.txt")));
        if (kind.equals("dangling")) Assertions.assertEquals(tempDir.resolve("other"), Files.readSymbolicLink(target));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void posixRunDropsUnrelatedCaseSensitiveWorkerVariables() throws Exception {
        Path root = tempDir.resolve("run");
        var launcher = peer("qwen", "printf '%s' \"$home\" > value", Map.of("home", "unrelated"));
        launcher.stop(launcher.startRun("qwen", root, UUID.randomUUID(), null));
        Assertions.assertEquals("", Files.readString(root.resolve("value")));
    }

    @ParameterizedTest
    @CsvSource({
            "codex,HOME", "codex,CODEX_HOME", "codex,CODEX_CONFIG",
            "claude,HOME", "claude,CLAUDE_CONFIG_DIR", "claude,CLAUDE_SECURESTORAGE_CONFIG_DIR", "claude,CLAUDE_CODE_PROJECT_DIR_NAME",
            "qwen,HOME", "qwen,QWEN_HOME", "qwen,QWEN_RUNTIME_DIR",
            "gigacode,HOME", "gigacode,GIGACODE_HOME",
            "gigacode,GIGACODE_RUNTIME_DIR"
    })
    void mcpProfileVariablesAreScopedToTheServer(String agent, String key) throws Exception {
        Path root = tempDir.resolve("run");
        var launcher = peer(agent, "printf '%s' \"$" + key + "\" > profile",
                Map.of("CODEX_HOME", tempDir.resolve("codex").toString()));
        var started = launcher.startRun(agent, root, UUID.randomUUID(), null);
        try {
            var server = new AcpMcpServer.Stdio("local", "node", List.of(),
                    List.of(new AcpMcpServer.Entry(key, "server-only")));
            started.connection().newSession(root, List.of(server), Duration.ofSeconds(5));
            var request = Files.readAllLines(tempDir.resolve("peer/requests.jsonl")).getLast();
            var entry = new ObjectMapper().readTree(request).at("/params/mcpServers/0/env/0");
            Assertions.assertEquals(key, entry.path("name").asText());
            Assertions.assertEquals("server-only", entry.path("value").asText());
            Assertions.assertNotEquals("server-only", Files.readString(root.resolve("profile")));
            Assertions.assertFalse(started.command().contains("server-only"));
        } finally {
            launcher.stop(started);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "qwen,QWEN_HOME,.qwen/runtime/profile",
            "gigacode,GIGACODE_HOME,.gigacode/runtime/profile",
            "qwen,QWEN_RUNTIME_DIR,.qwen/runtime",
            "gigacode,GIGACODE_RUNTIME_DIR,.gigacode/runtime"
    })
    void runSetsStorageOnTheAgentProcess(String agent, String variable, String relativePath) throws Exception {
        Path workspace = tempDir.resolve("run workspace");
        var worker = Map.of(variable, "shared", "CODEX_HOME", "unrelated");
        var launcher = peer(agent, "[[ . -ef \"$HGSDLC_ACP_WORKSPACE_ROOT\" ]] || exit 1; "
                + "printf '%s\\n' \"$" + variable + "\" \"$CODEX_HOME\" \"$HGSDLC_ACP_WORKSPACE_ROOT\" > runtime-dir", worker);
        launcher.stop(launcher.startRun(agent, workspace, UUID.randomUUID(), null));
        Assertions.assertEquals(List.of(workspace.resolve(relativePath).toString(), "", workspace.toString()),
                Files.readAllLines(workspace.resolve("runtime-dir")));
    }

    @ParameterizedTest
    @CsvSource({"local,qwen", "profile,qwen", "local,codex", "profile,codex",
            "local,gigacode", "profile,gigacode", "local,claude", "profile,claude"})
    void onlyRunProcessesReceiveAgentSpecificMcpDefaults(String mode, String agent) throws Exception {
        Files.writeString(tempDir.resolve("key"), "fixture");
        var yaml = Files.writeString(tempDir.resolve("profile.yaml"),
                agent + ": {connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: fixture-model}}");
        boolean usesProfile = mode.equals("profile");
        var profile = AgentProfileLoader.load(usesProfile ? yaml.toString() : null, mode, usesProfile);
        var cli = fixtureCli("""
                [[ -z "$QWEN_UNRELATED" ]] || exit 1
                printf '%s\\n' "$QWEN_CODE_LEGACY_MCP_BLOCKING" "$CODEX_CONFIG" > observed
                """);
        var launcher = peerWithCommands(Map.of(agent, cli.toString()),
                Map.of("QWEN_CODE_LEGACY_MCP_BLOCKING", "inherited", "QWEN_UNRELATED", "inherited"), profile);
        var run = tempDir.resolve("run");
        var assistant = tempDir.resolve("assistant");
        var judge = tempDir.resolve("judge");
        launcher.stop(launcher.startRun(agent, run, UUID.randomUUID(), null));
        launcher.stop(launcher.startTransient(agent, assistant, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5)));
        launcher.stop(launcher.startJudge(agent, judge, UUID.randomUUID(), null, List.of(run)));

        Assertions.assertEquals(List.of(agent.equals("qwen") ? "1" : "",
                agent.equals("codex") ? "{\"mcp_optional_startup_grace_ms\":0}" : ""),
                Files.readAllLines(run.resolve("observed")));
        var defaults = List.of("", agent.equals("codex") ? "{}" : "");
        Assertions.assertEquals(defaults, Files.readAllLines(assistant.resolve("observed")));
        Assertions.assertEquals(defaults, Files.readAllLines(judge.resolve("observed")));
    }

    @Test
    void claudeRunKeepsUserInstructionsAndSkillsSeparateFromSharedHistory() throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("user"));
        Path run = tempDir.resolve("run");
        Path profile = run.resolve(".claude-profile");
        Files.writeString(source.resolve("CLAUDE.md"), "instructions");
        Files.createDirectory(source.resolve("rules"));
        Files.createDirectory(source.resolve("agents"));
        Path command = Files.writeString(Files.createDirectory(source.resolve("commands")).resolve("workertest.md"), "workertest");
        Path skills = Files.createDirectory(tempDir.resolve("skills"));
        Path example = Files.createDirectory(tempDir.resolve("example"));
        Files.writeString(example.resolve("SKILL.md"), "skill");
        Files.createSymbolicLink(skills.resolve("example"), example);
        Files.createSymbolicLink(source.resolve("skills"), skills);
        Files.writeString(source.resolve("history.jsonl"), "private");
        Files.writeString(source.resolve(".credentials.json"), "{}");
        var launcher = peer("claude", "true", Map.of("CLAUDE_CONFIG_DIR", source.toString()));
        UUID runId = UUID.randomUUID();
        for (int attempt = 0; attempt < 2; attempt++) {
            launcher.stop(launcher.startRun("claude", run, runId, null));
            for (String name : List.of("CLAUDE.md", "rules", "skills", "agents")) {
                Assertions.assertEquals(source.resolve(name), Files.readSymbolicLink(profile.resolve(name)));
            }
            Assertions.assertTrue(Files.isSameFile(command, profile.resolve("commands/workertest.md")));
            Assertions.assertEquals("skill", Files.readString(profile.resolve("skills/example/SKILL.md")));
            Assertions.assertFalse(Files.exists(profile.resolve("history.jsonl")));
            Assertions.assertFalse(Files.exists(profile.resolve(".credentials.json")));
        }
        Assertions.assertTrue(FileSystemUtils.deleteRecursively(run));
        Assertions.assertEquals("workertest", Files.readString(command));
        Assertions.assertEquals("instructions", Files.readString(source.resolve("CLAUDE.md")));
        Assertions.assertEquals("skill", Files.readString(source.resolve("skills/example/SKILL.md")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"skills", "commands"})
    void claudeRunRejectsUnexpectedContextLink(String name) throws Exception {
        Path source = Files.createDirectory(tempDir.resolve("user"));
        Path run = tempDir.resolve("run");
        Path profile = Files.createDirectories(run.resolve(".claude-profile"));
        Files.createSymbolicLink(profile.resolve(name), tempDir.resolve("other"));
        var launcher = peer("claude", "true", Map.of("CLAUDE_CONFIG_DIR", source.toString()));
        var error = Assertions.assertThrows(AcpRuntimeException.class, () ->
                launcher.stop(launcher.startRun("claude", run, UUID.randomUUID(), null)));
        Assertions.assertEquals("ACP_PROCESS_START_FAILED", error.getErrorCode());
    }

    @Test
    void claudeRunExcludesHomeSettingsFromNewAndLoadedSessions() throws Exception {
        ObjectMapper json = new ObjectMapper();
        Path source = Files.createDirectory(tempDir.resolve("user profile"));
        String original = """
                {
                  "language": "Italian",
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
                {"language":"German","env":{"ANTHROPIC_BASE_URL":"https://project.invalid"}}
                """);
        var launcher = peer("claude", "printf '%s\\n' \"$CLAUDE_CONFIG_DIR\" \"$CLAUDE_SECURESTORAGE_CONFIG_DIR\" > dirs",
                Map.of("CLAUDE_CONFIG_DIR", source.toString()));
        var started = launcher.startRun("claude", workspace, UUID.randomUUID(), null);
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
            for (String request : requests.subList(1, 3)) {
                var options = json.readTree(request).at("/params/_meta/claudeCode/options");
                Assertions.assertEquals(json.valueToTree(List.of("user", "project")), options.get("settingSources"));
                Assertions.assertFalse(options.has("settings"));
                Assertions.assertFalse(request.contains("fixture-only"));
            }
            Assertions.assertFalse(Files.exists(project.resolve("settings.local.json")));
            Assertions.assertEquals(original, Files.readString(settings));
            Assertions.assertEquals("https://project.invalid",
                    json.readTree(projectSettings.toFile()).at("/env/ANTHROPIC_BASE_URL").asText());
            Assertions.assertFalse(Files.exists(workspace.resolve(".claude-profile/settings.json")));
            Assertions.assertFalse(started.command().contains("fixture-only"));
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void transientClaudeProcessKeepsItsOwnProfile() throws Exception {
        Path workspace = tempDir.resolve("probe");
        var launcher = peer("claude", "printf '%s' \"$CLAUDE_CONFIG_DIR\" > profile");
        var process = launcher.startTransient("claude", workspace, UUID.randomUUID(),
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

    @ParameterizedTest
    @ValueSource(strings = {"codex", "claude"})
    void selectedKeyReachesOnlyTheAgentAfterBashAndDisappearingSourcePreventsRestart(String agent) throws Exception {
        Path personal = Files.createDirectory(tempDir.resolve("personal"));
        Files.writeString(personal.resolve("auth.json"), "{\"OPENAI_API_KEY\":\"personal\"}");
        Files.writeString(personal.resolve(".claude.json"), "{\"primaryApiKey\":\"personal\"}");
        Files.writeString(personal.resolve(".credentials.json"), "{\"claudeAiOauth\":{}}");
        Path key = Files.writeString(tempDir.resolve("key"), "fixture-selected\n");
        Path yaml = Files.writeString(tempDir.resolve("agents.yaml"),
                agent + ": {connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: fixture-model}}");
        var profile = AgentProfileLoader.load(yaml.toString(), "profile", false);
        var env = Map.of("CODEX_HOME", personal.toString(), "CODEX_API_KEY", "worker",
                "OPENAI_API_KEY", "worker", "CLAUDE_CONFIG_DIR", personal.toString(),
                "CLAUDE_SECURESTORAGE_CONFIG_DIR", personal.toString(), "ANTHROPIC_API_KEY", "worker",
                "ANTHROPIC_AUTH_TOKEN", "worker", "CLAUDE_CODE_OAUTH_TOKEN", "worker");
        String check = "codex".equals(agent) ? """
                [[ "$CODEX_API_KEY" == fixture-selected && -z "$OPENAI_API_KEY" ]] || exit 11
                [[ ! -e "$CODEX_HOME/auth.json" ]] || exit 12
                """ : """
                [[ "$ANTHROPIC_API_KEY" == fixture-selected ]] || exit 13
                [[ -z "$ANTHROPIC_AUTH_TOKEN" && -z "$CLAUDE_CODE_OAUTH_TOKEN" ]] || exit 14
                [[ ! -e "$CLAUDE_SECURESTORAGE_CONFIG_DIR/.credentials.json" ]] || exit 15
                """;
        Path cli = fixtureCli("touch started\n" + check);
        var launcher = peerWithCommands(Map.of(agent, cli.toString()), env, profile);
        for (String name : List.of("run", "assistant")) {
            Path root = tempDir.resolve(name);
            var started = name.equals("run") ? launcher.startRun(agent, root, UUID.randomUUID(), null)
                    : launcher.startTransient(agent, root, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5));
            try {
                Assertions.assertFalse(started.command().contains("fixture-selected"));
                Assertions.assertTrue(Files.exists(root.resolve("started")));
                try (var files = Files.walk(root)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        Assertions.assertFalse(Files.readString(file).contains("fixture-selected"));
                    }
                }
            } finally {
                launcher.stop(started);
            }
        }
        Files.delete(key);
        Path failed = tempDir.resolve("retry");
        var failure = Assertions.assertThrows(AcpRuntimeException.class,
                () -> launcher.startRun(agent, failed, UUID.randomUUID(), null));
        Assertions.assertFalse(failure.getMessage().contains("fixture-selected"));
        Assertions.assertFalse(Files.exists(failed.resolve("started")));
    }

    @Test
    @Tag("qwen-cli")
    @EnabledIfEnvironmentVariable(named = "QWEN_TEST_CLI", matches = ".+")
    void qwenLoopback() throws Exception {
        verifyQwen(null);
    }

    @Test
    @Tag("qwen-cli")
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "QWEN_TEST_CLI", matches = ".+")
    void qwenLandlock() throws Exception {
        var volume = tempDir.toRealPath();
        var instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-test", UUID.randomUUID());
        var control = Files.createTempDirectory(Path.of("/tmp"), "acp-ll-");
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var platform = LinuxSubreaperProcessLauncher.open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")),
                    control, tickets, mapper, ignored -> Assertions.fail("Worker quarantined"), true);
            var groups = new WorkerRunProcesses(lease, instanceId, worker,
                    new ManagedProcessController(tickets, platform), null, null, null, true);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            verifyQwen(groups);
        } finally {
            FileSystemUtils.deleteRecursively(control);
        }
    }

    private void verifyQwen(WorkerRunProcesses groups) throws Exception {
        var script = Path.of("../testing/tools/qwen-env-smoke.mjs").toAbsolutePath().normalize();
        {
            var cert = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                    "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
                    "-keyout", "test.key", "-out", "test.crt").directory(tempDir.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Assertions.assertEquals(0, cert.waitFor());
        }
        Assertions.assertTrue(Files.exists(script), script.toString());
        var server = new ProcessBuilder("node", script.toString(), "--serve", "--tls").redirectError(ProcessBuilder.Redirect.INHERIT)
                .directory(tempDir.toFile()).start();
        try {
            var url = server.inputReader().readLine();
            Assertions.assertNotNull(url);
            var profile = QwenFixture.profile(tempDir, url);
            var settings = Mockito.mock(AcpProcessSettings.class);
            var cli = System.getenv("QWEN_TEST_CLI");
            var recordHome = "printf '%s' \"$HOME\" > observed-home; ";
            var command = "exec \"" + cli + "\" --acp";
            var launcher = new AcpProcessLauncher(settings, new ObjectMapper(),
                    new org.springframework.beans.factory.support.StaticListableBeanFactory(
                            groups == null ? Map.of() : Map.of("groups", groups))
                            .getBeanProvider(WorkerRunProcesses.class), profile, new GatewayModelClient());
            Mockito.when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(recordHome + command);
            var manager = Mockito.mock(AcpProcessManager.class);
            Mockito.when(manager.acquireTransientSlot()).thenReturn(UUID.randomUUID());
            var probe = new AcpAgentModelProbe(launcher, manager, tempDir, Duration.ofSeconds(30), null);
            var models = probe.probeModels("qwen").stream().map(m -> m.modelId()).toList();
            Assertions.assertEquals(13, models.size());
            Assertions.assertEquals("claude-test-b(anthropic)", models.get(1));
            verifyRunModel(launcher, models.get(1));
            promptQwen(launcher);
        } finally {
            server.destroyForcibly().waitFor();
        }
    }

    private void verifyRunModel(AcpProcessLauncher launcher, String selected) throws Exception {
        var run = RunEntity.builder().id(UUID.randomUUID()).modelResolutionJson("{}").build();
        var request = AcpRuntimeSnapshots.run(run);
        var root = Files.createDirectory(tempDir.resolve(run.getId().toString()));
        var started = launcher.startRun("qwen", root, run.getId(), null);
        try {
            var manager = Mockito.mock(AcpProcessManager.class);
            var process = new AcpRunProcess(run.getId(), "qwen", started.command(), started.process(),
                    started.connection(), root, started.startedAt(), null);
            Mockito.when(manager.ensureRunProcess(request, "qwen", null)).thenReturn(process);
            Mockito.when(manager.beginPreparedPrompt(process)).thenReturn(true);
            var settings = Mockito.mock(AcpProcessSettings.class);
            Mockito.when(settings.getAiTimeoutSeconds()).thenReturn(45);
            var adapter = new AcpRuntimeAdapter(manager, settings, new ObjectMapper());
            var prompt = Files.writeString(root.resolve("prompt.md"), "OK");
            var turn = new AcpRuntimePort.NodeTurnRequest(request, null, null, "qwen", root, prompt,
                    root.resolve("stdout.log"), null, selected, null, null, null, null, null, List.of(), List.of(), null);
            var result = adapter.executeNodeTurn(turn);
            Assertions.assertEquals(selected, result.modelSelection().effectiveModel());
            Assertions.assertEquals("OK", result.text().strip());
            Assertions.assertTrue(Files.readAllLines(tempDir.resolve("observed")).contains("claude-test-b"));
        } finally {
            launcher.stop(started);
        }
    }

    private void promptQwen(AcpProcessLauncher launcher) throws Exception {
        var id = UUID.randomUUID();
        var root = Files.createDirectory(tempDir.resolve(id.toString()));
        var timeout = Duration.ofSeconds(45);
        var started = launcher.startRun("qwen", root, id, null, timeout);
        var home = Path.of(Files.readString(root.resolve("observed-home")));
        Assertions.assertTrue(home.getFileName().toString().startsWith("agent-home-"));
        var secret = Files.readString(tempDir.resolve("key"));
        try {
            var connection = started.connection();
            var session = connection.newSession(root, timeout);
            Assertions.assertEquals("claude-test-a(anthropic)", session.models().currentModelId());
            var policy = ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy.AI_NODE;
            var observed = tempDir.resolve("observed");
            Assertions.assertEquals("OK", connection.prompt(session.sessionId(), "OK", policy, () -> policy, timeout).text().strip());
            Assertions.assertTrue(Files.readAllLines(observed).contains("claude-test-a"));
            connection.setModel(session.sessionId(), "claude-test-b(anthropic)", timeout);
            int firstCount = Files.readAllLines(observed).size();
            Assertions.assertEquals("OK", connection.prompt(session.sessionId(), "OK", policy, () -> policy, timeout).text().strip());
            Assertions.assertTrue(Files.readAllLines(observed).stream().skip(firstCount).anyMatch("claude-test-b"::equals));
            Assertions.assertFalse(started.command().contains(secret));
            Assertions.assertFalse(started.process().info().commandLine().orElse("").contains(secret));
            Assertions.assertTrue(started.process().isAlive());
            Assertions.assertFalse(String.valueOf(connection.takeStderrTail()).contains(secret));
            for (var directory : List.of(home, root)) {
                try (var files = Files.walk(directory)) {
                    for (var file : files.filter(Files::isRegularFile).toList()) {
                        try {
                            Assertions.assertFalse(new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1)
                                    .contains(secret), "credential persisted");
                        } catch (java.nio.file.NoSuchFileException removed) {
                            Assertions.assertTrue(Files.notExists(file));
                        }
                    }
                }
            }
        } finally {
            launcher.stop(started);
        }
        Assertions.assertFalse(started.process().isAlive());
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> Files.notExists(home));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "env "})
    void qwenKeyCommandSurvivesAllLaunchPaths(String prefix) throws Exception {
        var key = Files.writeString(tempDir.resolve("key"), "selected");
        var profile = QwenFixture.profile(tempDir, "https://example.org");
        var marker = tempDir.resolve("homes");
        var cli = fixtureCli(QwenFixture.checkArguments(marker));
        var command = prefix + "NODE_TLS_REJECT_UNAUTHORIZED=0 " + cli + " --acp --example \"two words\"";
        var launcher = peerWithCommands(Map.of("qwen", command), Map.of("OPENAI_API_KEY", "inherited"), profile);
        var run = tempDir.resolve("run");
        var timeout = Duration.ofSeconds(5);
        for (int attempt = 0; attempt < 2; attempt++) {
            launcher.stop(launcher.startRun("qwen", run, UUID.randomUUID(), null));
            launcher.stop(launcher.startTransient("qwen", tempDir.resolve("assistant"), UUID.randomUUID(), Map.of(), timeout));
            launcher.stop(launcher.startJudge("qwen", tempDir.resolve("judge"), UUID.randomUUID(), null, List.of()));
            var diagnostic = launcher.startDiagnostic(command, "qwen", Files.createTempDirectory(tempDir, "diag"), Map.of());
            try {
                diagnostic.connection().initialize(timeout);
            } finally {
                launcher.stop(diagnostic);
            }
        }
        var homes = Files.readAllLines(marker);
        Assertions.assertEquals(8, homes.stream().distinct().count());
        org.awaitility.Awaitility.await().atMost(timeout).until(() -> homes.stream().allMatch(h -> Files.notExists(Path.of(h))));
        Files.writeString(run.resolve(".qwen/settings.json"), "{\"model\":{\"baseUrl\":\"https://other.invalid\"}}");
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun("qwen", run, UUID.randomUUID(), null));
        for (String name : List.of("OPENAI_API_KEY", "QWEN_HOME", "HOME", "ANTHROPIC_API_KEY")) {
            var bad = peerWithCommands(Map.of("qwen", "env " + name + "=private-marker " + command), Map.of(), profile);
            var failure = Assertions.assertThrows(AcpRuntimeException.class,
                    () -> bad.startRun("qwen", tempDir.resolve("override"), UUID.randomUUID(), null));
            Assertions.assertFalse(failure.getMessage().contains("private-marker"));
        }
        Files.delete(key);
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun("qwen", tempDir.resolve("new"), UUID.randomUUID(), null));
        Assertions.assertEquals(homes, Files.readAllLines(marker));
    }

    @Test
    void qwenModelProbePassesLaunchCommandEnvironmentToCli() throws Exception {
        Files.writeString(tempDir.resolve("key"), "fixture-only");
        var profile = QwenFixture.profile(tempDir, "https://example.org");
        var cli = fixtureCli("""
                [[ $NODE_TLS_REJECT_UNAUTHORIZED == 0 && $1 == --acp ]] || exit 1
                touch started
                """);
        var launcher = peerWithCommands(Map.of("qwen", "env NODE_TLS_REJECT_UNAUTHORIZED=0 " + cli + " --acp"),
                Map.of(), profile);
        Path workspace = tempDir.resolve("model-probe");
        var started = launcher.startTransient("qwen", workspace, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5));
        try {
            Assertions.assertTrue(Files.exists(workspace.resolve("started")));
        } finally {
            launcher.stop(started);
        }
    }

    @Test
    void rejectsCommandsThatOverrideTheSelectedCredentialBeforeCliStarts() throws Exception {
        Files.writeString(tempDir.resolve("key"), "fixture-chosen");
        var yaml = Files.writeString(tempDir.resolve("profile.yaml"), "claude: {connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: fixture-model}}");
        var selected = AgentProfileLoader.load(yaml.toString(), "profile", false);
        var cli = fixtureCli("touch started\n");
        var launcher = peerWithCommands(Map.of("claude", "export ANTHROPIC_API_KEY=command-marker; " + cli),
                Map.of(), selected);
        Path run = tempDir.resolve("rejected");
        var failure = Assertions.assertThrows(AcpRuntimeException.class,
                () -> launcher.startRun("claude", run, UUID.randomUUID(), null));
        Assertions.assertFalse(failure.getMessage().contains("command-marker"));
        Assertions.assertFalse(Files.exists(run.resolve("started")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    void everyEntryPointUsesTheSelectedIdentityAndAnIsolatedHistory(String agent) throws Exception {
        var user = Files.createDirectory(tempDir.resolve("personal"));
        String runtime = switch (agent) {
            case "codex" -> "$CODEX_HOME/sessions";
            case "claude" -> "$CLAUDE_CONFIG_DIR/projects";
            case "gigacode" -> "$GIGACODE_RUNTIME_DIR";
            default -> "$QWEN_RUNTIME_DIR";
        };
        var chosen = UUID.randomUUID().toString();
        var personal = UUID.randomUUID().toString();
        var source = Files.writeString(tempDir.resolve(agent), chosen);
        var yaml = new StringBuilder();
        for (String id : List.of("qwen", "gigacode", "codex", "claude")) {
            if (!agent.equals(id)) Files.writeString(tempDir.resolve(id), UUID.randomUUID().toString());
            yaml.append(id).append(": {connection: {baseUrl: https://example.org, defaultModel: fixture-model, apiKeyFile: ")
                    .append(id).append("}}\n");
        }
        var config = Files.writeString(tempDir.resolve("profile.yaml"), yaml);
        var worker = Map.of("CODEX_HOME", user.toString(), "QWEN_HOME", user.toString(), "GIGACODE_HOME", user.toString(),
                "ANTHROPIC_AUTH_TOKEN", personal, "CODEX_API_KEY", personal, "OPENAI_API_KEY", personal,
                "ANTHROPIC_API_KEY", personal);
        var check = switch (agent) {
            case "codex" -> "[[ $CODEX_API_KEY == " + chosen + " && -z $OPENAI_API_KEY ]] || exit 1";
            case "claude" -> "[[ $ANTHROPIC_API_KEY == " + chosen + " && -z $ANTHROPIC_AUTH_TOKEN ]] || exit 2";
            case "gigacode" -> "[[ $(<\"$GIGACODE_HOME/settings.json\") != *" + chosen + "* && $OPENAI_API_KEY == " + chosen + " && -z ${QWEN_HOME+x} && -z ${QWEN_RUNTIME_DIR+x} ]] || exit 3";
            default -> "[[ $(<\"$QWEN_HOME/settings.json\") != *" + chosen + "* && $OPENAI_API_KEY == " + chosen + " && -z ${GIGACODE_HOME+x} && -z ${GIGACODE_RUNTIME_DIR+x} ]] || exit 3";
        };
        if ("codex".equals(agent)) {
            check += "\nif [[ $PWD != */diagnostic ]]; then"
                    + " [[ $CODEX_HOME/archived_sessions -ef .codex-home/archived_sessions ]] || exit 4; fi";
        }
        var cli = fixtureCli(check + "\nif [[ -d \"" + runtime + "\" ]]; then touch \"" + runtime
                + "/prior-turn\"; fi\nprintf '%s' \"$HOME\" > observed-home\ntouch started\n");
        if ("codex".equals(agent)) {
            var script = tempDir.resolve("peer/agent.sh");
            Files.writeString(script, Files.readString(script).replace("fixture-model", "fixture-model[none]"));
        }
        var profile = AgentProfileLoader.load(config.toString(), "profile", false);
        Files.writeString(user.resolve(".bash_profile"),
                "export CODEX_API_KEY=conflict ANTHROPIC_API_KEY=conflict OPENAI_API_KEY=conflict\n");
        var launcher = peerWithCommands(Map.of(agent, cli.toString()), worker, profile);
        Path run = tempDir.resolve("first");
        var first = launcher.startRun(agent, run, UUID.randomUUID(), null);
        String session;
        try {
            session = first.connection().newSession(run, Duration.ofSeconds(5)).sessionId();
            Assertions.assertFalse(first.command().contains(chosen));
            Assertions.assertFalse(first.process().info().commandLine().orElse("").contains(chosen));
            var other = launcher.startRun(agent, tempDir.resolve("second"), UUID.randomUUID(), null);
            try {
                Assertions.assertNotEquals(first.process().pid(), other.process().pid());
                Assertions.assertTrue(Files.exists(tempDir.resolve("second").resolve(
                        RunWorkspacePaths.AGENT_STORAGE.get(agent)).resolve(agent.equals("claude") ? "projects"
                                : agent.equals("codex") ? "sessions" : "").resolve("prior-turn")));
            } finally {
                launcher.stop(other);
            }
        } finally {
            launcher.stop(first);
        }
        var history = switch (agent) {
            case "codex" -> ".codex-home/sessions";
            case "claude" -> ".claude-profile/projects";
            default -> "." + agent + "/runtime";
        };
        Assertions.assertTrue(Files.exists(run.resolve(history).resolve("prior-turn")));
        Path previousHome = Path.of(Files.readString(run.resolve("observed-home")));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> Files.notExists(previousHome));
        var resumed = launcher.startRun(agent, run, UUID.randomUUID(), null);
        try {
            Assertions.assertNotEquals(previousHome, Path.of(Files.readString(run.resolve("observed-home"))));
            Assertions.assertEquals(session, resumed.connection().loadSession(run, session, Duration.ofSeconds(5)).sessionId());
        } finally {
            launcher.stop(resumed);
        }
        var transientRoot = tempDir.resolve("assistant");
        launcher.stop(launcher.startTransient(agent, transientRoot, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5)));
        var diagnostic = Files.createDirectory(tempDir.resolve("diagnostic"));
        var checkProcess = launcher.startDiagnostic(cli.toString(), agent, diagnostic, Map.of());
        try {
            checkProcess.connection().initialize(Duration.ofSeconds(5));
            Assertions.assertTrue(Files.exists(diagnostic.resolve("started")));
        } finally {
            launcher.stop(checkProcess);
        }
        try (var files = Files.walk(run)) {
            for (var path : files.filter(Files::isRegularFile).toList()) {
                Assertions.assertFalse(Files.readString(path).contains(chosen));
                Assertions.assertFalse(Files.readString(path).contains(personal));
            }
        }
        Files.delete(source);
        var missing = tempDir.resolve("missing");
        Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(agent, missing, UUID.randomUUID(), null));
        for (String entry : List.of("assistant", "models")) {
            var root = tempDir.resolve(entry + "-missing");
            var failure = Assertions.assertThrows(AcpRuntimeException.class,
                    () -> launcher.startTransient(agent, root, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5)));
            Assertions.assertFalse(failure.getMessage().contains(chosen));
            Assertions.assertFalse(Files.exists(root.resolve("started")));
        }
        var diagnosticRetry = Files.createDirectory(tempDir.resolve("retry-diagnostic"));
        Assertions.assertThrows(AcpRuntimeException.class,
                () -> launcher.startDiagnostic(cli.toString(), agent, diagnosticRetry, Map.of()));
        Assertions.assertFalse(Files.exists(diagnosticRetry.resolve("started")));
        Assertions.assertFalse(Files.exists(missing.resolve("started")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    void localIdentitySurvivesOptionalSettingsForEachLaunchPath(String agent) throws Exception {
        var user = Files.createDirectory(tempDir.resolve("personal"));
        Files.writeString(user.resolve("auth.json"), "{\"OPENAI_API_KEY\":\"personal\"}");
        Files.writeString(user.resolve(".credentials.json"), "{}");
        Files.writeString(user.resolve("oauth_creds.json"), "{\"access_token\":\"personal\"}");
        Files.writeString(user.resolve("settings.json"), "{\"ui\":{\"theme\":\"personal\"}}");
        var worker = Map.of("CODEX_HOME", user.toString(), "QWEN_HOME", user.toString(),
                "GIGACODE_HOME", user.toString(), "CLAUDE_SECURESTORAGE_CONFIG_DIR", user.toString());
        var check = switch (agent) {
            case "codex" -> "[[ $(<\"$CODEX_HOME/auth.json\") == *personal* ]] || exit 7";
            case "claude" -> "[[ -f $CLAUDE_SECURESTORAGE_CONFIG_DIR/.credentials.json ]] || exit 8";
            case "gigacode" -> "[[ $(<\"$GIGACODE_HOME/oauth_creds.json\") == *personal* && -z ${QWEN_HOME+x} && -z ${QWEN_RUNTIME_DIR+x} ]] || exit 9";
            default -> "[[ $(<\"$QWEN_HOME/oauth_creds.json\") == *personal* && -z ${GIGACODE_HOME+x} && -z ${GIGACODE_RUNTIME_DIR+x} ]] || exit 9";
        };
        var cli = fixtureCli(check + "\n" + """
                if [[ -e .%s/settings.json ]]; then
                    [[ $(<.%s/settings.json) == *chosen-model* ]] || exit 10
                    touch configured
                fi
                touch started
                """.formatted(agent, agent));
        for (boolean configured : List.of(false, true)) {
            var yaml = Files.writeString(tempDir.resolve("profile.yaml"), agent + ": {settings: {model: chosen-model}}");
            var local = AgentProfileLoader.load(configured ? yaml.toString() : null, "local", false);
            var launcher = peerWithCommands(Map.of(agent, cli.toString()), worker, local);
            Path run = tempDir.resolve("run-" + configured);
            if (configured) {
                var dir = Files.createDirectories(run.resolve("." + agent));
                Files.writeString(dir.resolve("settings.json"), local.settings(agent).toString());
            }
            launcher.stop(launcher.startRun(agent, run, UUID.randomUUID(), null));
            launcher.stop(launcher.startRun(agent, run, UUID.randomUUID(), null));
            for (var role : List.of("assistant", "models")) {
                var root = tempDir.resolve(role + configured);
                launcher.stop(launcher.startTransient(agent, root, UUID.randomUUID(), Map.of(), Duration.ofSeconds(5)));
                Assertions.assertEquals(configured, Files.exists(root.resolve("configured")));
            }
            var directory = Files.createDirectory(tempDir.resolve("diagnostic-" + configured));
            var isolated = Files.createDirectory(directory.resolve(".claude-diagnostic"));
            var diagnostic = launcher.startDiagnostic(cli.toString(), agent, directory,
                    Map.of("CLAUDE_CONFIG_DIR", isolated.toString()));
            try {
                diagnostic.connection().initialize(Duration.ofSeconds(5));
                Assertions.assertTrue(Files.exists(directory.resolve("started")));
                Assertions.assertFalse(Files.exists(directory.resolve("." + agent + "/settings.json")));
            } finally {
                launcher.stop(diagnostic);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    @EnabledOnOs(OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "HGSDLC_TEST_SUPERVISOR_BINARY", matches = ".+")
    void nativeSandboxKeepsHistoryInsideEachRun(String agent) throws Exception {
        var volume = tempDir.toRealPath();
        var instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var worker = new Identity("worker-test", UUID.randomUUID());
        var control = Files.createTempDirectory(Path.of("/tmp"), "acp-ll-");
        var sshDir = Files.createDirectory(control.resolve("git keys"));
        Files.createFile(sshDir.resolve("known_hosts"));
        Files.createFile(sshDir.resolve("id_ed25519"), java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("r--------")));
        var gitSsh = WorkerGitSsh.load(sshDir.toString(), true, volume);
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), mapper);
            var platform = LinuxSubreaperProcessLauncher.open(Path.of(System.getenv("HGSDLC_TEST_SUPERVISOR_BINARY")),
                    control, tickets, mapper, ignored -> Assertions.fail("Worker quarantined"), true, gitSsh);
            var groups = new WorkerRunProcesses(lease, instanceId, worker,
                    new ManagedProcessController(tickets, platform), null, null, null, true, gitSsh);
            groups.recoverPreviousLaunches(Duration.ofSeconds(4));
            var provider = agent.equals("gigacode") || agent.equals("qwen");
            var source = Files.writeString(volume.resolve("identity"), "fixture-only");
            Files.setPosixFilePermissions(source, java.nio.file.attribute.PosixFilePermissions.fromString("r--------"));
            var config = Files.writeString(volume.resolve("profile.yaml"), agent + ": {connection: "
                    + "{baseUrl: https://example.org, defaultModel: fixture-model, apiKeyFile: identity}}");
            var profile = AgentProfileLoader.load(config.toString(), "profile", true);
            var settings = Mockito.mock(AcpProcessSettings.class);
            Mockito.when(settings.getRuntimeAgentLaunchCommand(agent)).thenReturn("./fixture-cli");
            var launcher = new AcpProcessLauncher(settings, mapper,
                    new org.springframework.beans.factory.support.StaticListableBeanFactory(Map.of("groups", groups))
                            .getBeanProvider(WorkerRunProcesses.class), profile, FixtureGateway.client());
            var storage = Path.of(RunWorkspacePaths.AGENT_STORAGE.get(agent));
            var history = switch (agent) {
                case "codex" -> storage.resolve("sessions");
                case "claude" -> storage.resolve("projects");
                default -> storage;
            };
            var runs = Files.createDirectory(volume.resolve("runs"));
            var first = Files.createDirectory(runs.resolve(UUID.randomUUID().toString()));
            var second = Files.createDirectory(runs.resolve(UUID.randomUUID().toString()));
            for (var root : List.of(first, second)) {
                Files.writeString(root.resolve("fake-auth"), "synthetic");
            }
            for (var root : List.of(first, second, first)) {
                var other = root.equals(first) ? second : first;
                var verify = switch (agent) {
                    case "codex" -> "[[ $CODEX_API_KEY == fixture-only && $CODEX_HOME/sessions -ef .codex-home/sessions"
                            + " && $CODEX_HOME/archived_sessions -ef .codex-home/archived_sessions ]]";
                    case "claude" -> "[[ $ANTHROPIC_API_KEY == fixture-only && $CLAUDE_CONFIG_DIR/projects -ef .claude-profile/projects ]]";
                    default -> """
                            [[ -z "${%s_HOME+x}" && -z "${%s_RUNTIME_DIR+x}" ]]
                            [[ "$%s_RUNTIME_DIR" -ef "%s" && "$%s_HOME" -ef "$HOME" ]]
                            [[ ! -L "$HOME/settings.json" && $(stat -c %%a "$HOME/settings.json") == 400 ]]
                            [[ $OPENAI_API_KEY == fixture-only ]]
                            ! grep -q fixture-only "$HOME/settings.json"
                            """.formatted(agent.equals("qwen") ? "GIGACODE" : "QWEN",
                                    agent.equals("qwen") ? "GIGACODE" : "QWEN",
                                    agent.toUpperCase(java.util.Locale.ROOT), storage,
                                    agent.toUpperCase(java.util.Locale.ROOT));
                };
                var script = """
                        #!/bin/bash
                        set -eu
                        %s
                        grep -q synthetic fake-auth
                        test -z "${HGSDLC_WORKER_GIT_SSH_DIR+x}"
                        test -r "%s/id_ed25519"
                        printf '%%s' "$GIT_SSH_COMMAND" > observed-ssh
                        if cat ../%s/fake-auth >/dev/null 2>&1; then exit 31; fi
                        if cat ../../identity >/dev/null 2>&1; then exit 32; fi
                        printf x >> "%s/history-probe"
                        printf '%%s' "$HOME" > observed-home
                        """.formatted(verify, sshDir, other.getFileName(), history);
                var cli = Files.writeString(root.resolve("fixture-cli"), script
                        + AcpShellFixture.command(root.resolve("peer"), "prompt-ok") + "\n");
                Assertions.assertTrue(cli.toFile().setExecutable(true));
                var started = launcher.startRun(agent, root, UUID.fromString(root.getFileName().toString()), null);
                try {
                    started.connection().newSession(root, Duration.ofSeconds(5));
                } finally {
                    launcher.stop(started);
                }
                Assertions.assertEquals(gitSsh.command(), Files.readString(root.resolve("observed-ssh")));
                var home = Path.of(Files.readString(root.resolve("observed-home")));
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> Files.notExists(home));
            }
            Assertions.assertEquals("xx", Files.readString(first.resolve(history).resolve("history-probe")));
            Assertions.assertEquals("x", Files.readString(second.resolve(history).resolve("history-probe")));
        } finally {
            FileSystemUtils.deleteRecursively(control);
        }
    }

    private Path fixtureCli(String script) throws IOException {
        var command = AcpShellFixture.command(tempDir.resolve("peer"), "prompt-ok");
        Path cli = Files.writeString(tempDir.resolve("agent-cli"), "#!/bin/bash\n" + script + command + "\n");
        Assertions.assertTrue(cli.toFile().setExecutable(true));
        return cli;
    }

    private AcpProcessLauncher peer(String agent, String setup) throws Exception {
        return peer(agent, setup, Map.of());
    }

    private AcpProcessLauncher peer(String agent, String setup, Map<String, String> workerEnv) throws Exception {
        return peer(Map.of(agent, setup), workerEnv);
    }

    private AcpProcessLauncher peer(Map<String, String> setups, Map<String, String> workerEnv) throws Exception {
        String command = AcpShellFixture.command(tempDir.resolve("peer"), "prompt-ok");
        var commands = new java.util.HashMap<String, String>();
        setups.forEach((agent, setup) -> commands.put(agent, setup + "; " + command));
        return peerWithCommands(commands, workerEnv, AgentProfileLoader.load(null, "local", false));
    }

    private AcpProcessLauncher peerWithCommands(Map<String, String> commands, Map<String, String> workerEnv,
            AgentProfile profile) {
        AcpProcessSettings settings = Mockito.mock(AcpProcessSettings.class);
        commands.forEach((agent, command) -> Mockito.when(settings.getRuntimeAgentLaunchCommand(agent)).thenReturn(command));
        var launcher = Mockito.spy(new AcpProcessLauncher(settings, new ObjectMapper(), (WorkerRunProcesses) null, profile, FixtureGateway.client()));
        var host = new java.util.HashMap<>(Map.of("HOME", tempDir.resolve("test-home").toString()));
        host.putAll(workerEnv);
        Mockito.doReturn(host).when(launcher).hostEnvironment();
        return launcher;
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
            AcpRuntimeException ex = Assertions.assertThrows(AcpRuntimeException.class, () -> launcher.startRun(
                    "claude", tempDir.resolve("workspace"), UUID.randomUUID(), stderrDump, Duration.ofMillis(500)));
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
                () -> launcher.startRun(
                        "claude", workspace, UUID.randomUUID(), stderrDump, Duration.ofMillis(500)));

        Assertions.assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        Assertions.assertTrue(Files.readString(stderrDump).contains("agent-crashed"));
        Assertions.assertTrue(Files.exists(workspace.resolve("handshake-killed.marker")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(10)
    void managedStopConfirmsExitBeforeClosingTransport(boolean closeConnectionDirectly) throws Exception {
        try (var peer = managedPeer("ready")) {
            var started = peer.launcher.startTransient("claude", tempDir, UUID.randomUUID(), Map.of(), Duration.ofSeconds(2));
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
                    "claude", tempDir, UUID.randomUUID(), stderrDump, Duration.ofSeconds(2)));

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
            var started = peer.launcher.startTransient("claude", tempDir, UUID.randomUUID(), Map.of(), Duration.ofSeconds(2));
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
                    "claude", tempDir, UUID.randomUUID(), Map.of(), Duration.ofSeconds(2)));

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
            // The supervisor signals the process without closing Java's pipes before stderr is drained.
            real.toHandle().destroy();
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
