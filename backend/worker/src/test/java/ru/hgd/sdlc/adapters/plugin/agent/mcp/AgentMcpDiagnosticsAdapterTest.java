package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpDiagnosticsAdapterTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe probe = mock(AgentMcpProbe.class);
    private final RunWorkspaceBootstrap bootstrap = mock(RunWorkspaceBootstrap.class);
    private final AtomicReference<Path> root = new AtomicReference<>();

    private McpDiagnosticResult diagnose(boolean admin, Duration timeout) throws Exception {
        return diagnose(admin, timeout, "codex-acp", false, Map.of());
    }

    private McpDiagnosticResult diagnose(boolean admin, Duration timeout, String launchCommand, boolean login,
                                         Map<String, String> env) throws Exception {
        var settings = mock(SettingsService.class);
        when(settings.isAgentLoginShellEnabled()).thenReturn(login);
        var agents = mock(AgentWorkspaceSettings.class);
        when(agents.getRuntimeCodingAgent()).thenReturn("codex");
        when(settings.getWorkspaceRoot()).thenReturn(temp.resolve("runtime-workspace").toString());
        when(agents.getRuntimeAgentLaunchCommand("codex")).thenReturn(launchCommand);
        when(probe.supports("codex")).thenReturn(true);
        var renderers = List.<AgentMcpConfigRenderer>of(new CodexMcpConfigRenderer());
        var materializer = new McpWorkspaceMaterializer(json, renderers);
        var adapter = new AgentMcpDiagnosticsAdapter(agents, settings,
                materializer, bootstrap,
                new AcpProcessLauncher(settings, json), List.of(probe));
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid",
                "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"fixture"}}}}
                """);
        return adapter.diagnose("example", new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()),
                env, admin, false, timeout);
    }

    @ParameterizedTest
    @ValueSource(strings = {"codex", "qwen", "gigacode"})
    void diagnosticFilesAndArgsMatchRunForTheSameUiSecret(String agent) throws Exception {
        var renderers = List.<AgentMcpConfigRenderer>of(new CodexMcpConfigRenderer(),
                new QwenMcpConfigRenderer(), new GigacodeMcpConfigRenderer());
        var id = UUID.randomUUID();
        var setting = new McpRunSnapshot.Setting(McpTransport.HTTP, json.readTree("""
                {"server_name":"demo","connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"%s"}}}}
                """.formatted(id)), List.of());
        var snapshot = new McpRunSnapshot(1, null, Map.of("demo", setting),
                Map.of("step", new McpRunSnapshot.NodeBinding(List.of("demo"), List.of("demo"), List.of())), List.of());
        var run = mock(RunEntity.class);
        when(run.getMcpSnapshotJson()).thenReturn(json.writeValueAsString(snapshot));
        var flow = mock(FlowModel.class);
        when(flow.getCodingAgent()).thenReturn(agent);
        var node = mock(NodeModel.class);
        when(node.getId()).thenReturn("step");
        var materializer = new McpWorkspaceMaterializer(json, renderers, key -> java.util.Optional.of("fixture-secret"));
        var runConfig = materializer.materialize(run, flow, node, temp.resolve("main"), temp);
        var diagnostic = materializer.materialize(new AgentMcpConfigRenderer.RenderRequest(
                agent, temp.resolve("main"), temp, Map.of("demo", setting), List.of("demo")));
        assertEquals(runConfig.filesToWrite(), diagnostic.filesToWrite());
        assertEquals(runConfig.additionalCliArgs(), diagnostic.additionalCliArgs());
        assertFalse(diagnostic.filesToWrite().toString().contains("fixture-secret"));
        assertTrue(runConfig.environment().containsValue("fixture-secret"));
    }

    @Test
    void openCodeIsUnsupportedWithoutStartingAnAgentOrCreatingFiles() {
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("opencode");
        var adapter = new AgentMcpDiagnosticsAdapter(settings, null, null, bootstrap, null, List.of(
                new ClaudeMcpDiagnostics(json), new CodexMcpDiagnostics(json), new QwenMcpDiagnostics(json)));
        var result = adapter.diagnose("example", null, Map.of(), true, false, Duration.ofSeconds(2));
        assertEquals("UNSUPPORTED", result.stage());
        assertEquals("opencode", result.agent());
        verifyNoInteractions(bootstrap);
        verify(settings, never()).getRuntimeAgentLaunchCommand(anyString());
    }

    @Test
    void diagnosticAcpDoesNotLogDraftValuesFromEitherStream() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger("ru.hgd.sdlc.adapters.plugin.agent");
        var events = new ListAppender<ILoggingEvent>();
        var previous = logger.getLevel();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        try {
            var launcher = new AcpProcessLauncher(null, json);
            String command = "echo \"failed: $MCP_KEY\"; echo \"stderr: $MCP_KEY\" >&2; exit 1";
            try (var request = new AgentMcpProbe.Request("qwen", "example", command, temp, List.of(),
                    Map.of("MCP_KEY", "fixture-draft-value"), System.nanoTime() + Duration.ofSeconds(5).toNanos(), launcher)) {
                assertThrows(java.io.IOException.class, () -> new QwenMcpDiagnostics(json).diagnose(request));
            }
            assertFalse(events.list.stream().anyMatch(event -> event.getFormattedMessage().contains("fixture-draft-value")));
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void timeoutReturnsWhileWorkspacePreparationIsBlocked() throws Exception {
        var preparing = new CompletableFuture<Path>();
        var resume = new CompletableFuture<Void>();
        var timeout = Duration.ofSeconds(1);
        when(bootstrap.materializeAgentSettingsJson(eq("codex"), any())).thenAnswer(call -> {
            preparing.complete(call.getArgument(1));
            resume.join();
            return null;
        });
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> diagnose(true, timeout, "codex-acp", false, Map.of()));
            try {
                root.set(preparing.get(3, TimeUnit.SECONDS));
                assertEquals("TIMEOUT", result.get(3, TimeUnit.SECONDS).stage());
            } finally {
                resume.complete(null);
            }
        }
        for (int i = 0; i < 100 && Files.exists(root.get()); i++) Thread.sleep(10);
        assertFalse(Files.exists(root.get()));
        verify(probe, never()).diagnose(any());
    }

    @Test
    void rendersSelectedAgentConfigAndCleansUpAfterSuccess() throws Exception {
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            String config = Files.readString(request.workspace().resolve(".codex-home/config.toml"));
            assertTrue(config.contains("bearer_token_env_var = "));
            return McpDiagnosticResult.connected();
        });
        var result = diagnose(false, Duration.ofSeconds(5));
        assertEquals(temp.resolve("runtime-workspace"), root.get().getParent());
        assertTrue(Files.isDirectory(root.get().getParent()));
        assertEquals("codex", result.agent());
        assertTrue(result.success());
        assertFalse(Files.exists(root.get()));
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, false", "true, true"})
    void nativeLaunchKeepsRunLoginShellAndProfilePrecedence(boolean login, boolean fromPath) throws Exception {
        Path profile = temp.resolve("profile");
        Files.writeString(profile, """
                export PATH="$FIXTURE_BIN:$PATH"
                export MCP_TEST_VAR=profile
                if shopt -q login_shell; then export TEST_LOGIN=yes; else export TEST_LOGIN=no; fi
                """);
        Path bin = Files.createDirectory(temp.resolve("operator's tools"));
        Path cli = bin.resolve("codex-acp");
        Files.writeString(cli, """
                #!/bin/sh
                [ "$CODEX_HOME" = "$HGSDLC_ACP_WORKSPACE_ROOT/.codex-home" ] || exit 3
                [ "$TEST_LOGIN" = yes ] && [ "$MCP_TEST_VAR" = profile ] || exit 1
                [ "$#" = 0 ] || exit 2
                read -r frame
                echo '{"id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"@agentclientprotocol/codex-acp"}}}'
                read -r frame
                echo '{"id":2,"result":{"sessionId":"s"}}'
                echo '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"mcp"}]}}}'
                read -r frame
                printf '%s\\n' '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"**MCP servers:** 1 (1 connected)\\n\\n**Connected**\\n- `example`: 0 tools"}}}}'
                echo '{"id":3,"result":{"stopReason":"end_turn"}}'
                """);
        assertTrue(cli.toFile().setExecutable(true));
        when(probe.diagnose(any())).thenAnswer(call -> new CodexMcpDiagnostics(json).diagnose(call.getArgument(0)));
        String configured = fromPath ? "codex-acp" : "\"" + cli + "\"";
        var result = diagnose(true, Duration.ofSeconds(5), configured, login,
                Map.of("BASH_ENV", profile.toString(), "FIXTURE_BIN", bin.toString(), "MCP_TEST_VAR", "draft"));
        assertTrue(result.success(), result.toString());
    }

    @Test
    void failedAgentDoesNotExposeStderrOrRawExceptions() throws Exception {
        var bridge = Files.writeString(temp.resolve("codex-acp"), """
                #!/bin/sh
                printf '%010000d private-credentials' 0 >&2
                exit 37
                """);
        assertTrue(bridge.toFile().setExecutable(true));
        when(probe.diagnose(any())).thenAnswer(call -> new CodexMcpDiagnostics(json).diagnose(call.getArgument(0)));
        var result = diagnose(true, Duration.ofSeconds(5), bridge.toString(), false, Map.of());
        assertEquals("AGENT_STATUS", result.stage());
        assertFalse(json.valueToTree(result).has("output"));
        assertFalse(json.writeValueAsString(result).contains("private-credentials"));
        doThrow(new java.io.IOException("private-credentials")).when(probe).diagnose(any());
        assertFalse(json.writeValueAsString(diagnose(true, Duration.ofSeconds(5))).contains("private-credentials"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void rejectsBareAgentVariablesBeforeLaunch(String agent) throws Exception {
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn(agent);
        when(probe.supports(agent)).thenReturn(true);
        var adapter = new AgentMcpDiagnosticsAdapter(settings, null, null, null, null, List.of(probe));
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/?x=$TOKEN"}}
                """);
        var result = adapter.diagnose("example", new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()),
                Map.of(), false, false, Duration.ofSeconds(5));
        assertEquals("ADMIN_REQUIRED", result.errorCode());
    }

    @Test
    void timeoutStopsAnAgentDuringTheAcpHandshake() throws Exception {
        var pid = temp.resolve("pid");
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            return new QwenMcpDiagnostics(json).diagnose(request);
        });
        String command = "echo $$ > '" + pid + "' && exec sleep 60";
        var result = diagnose(true, Duration.ofSeconds(2), command, false, Map.of());
        assertEquals("TIMEOUT", result.stage());
        long agentPid = Long.parseLong(Files.readString(pid).trim());
        assertFalse(ProcessHandle.of(agentPid).map(ProcessHandle::isAlive).orElse(false));
        assertFalse(Files.exists(root.get()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void crashedAcpAgentCannotLeaveAStdioServerRunning(String agent) throws Exception {
        var launcher = new AcpProcessLauncher(mock(SettingsService.class), json);
        String command = "sleep 15 & echo $! > child.pid; sleep 0.2; exit 3";
        try (var request = new AgentMcpProbe.Request(agent, "example", command, temp, List.of(),
                Map.of(), System.nanoTime() + Duration.ofSeconds(3).toNanos(), launcher)) {
            assertThrows(java.io.IOException.class, () -> new QwenMcpDiagnostics(json).diagnose(request));
        }
        var child = ProcessHandle.of(Long.parseLong(Files.readString(temp.resolve("child.pid")).trim()));
        try {
            assertFalse(child.filter(ProcessHandle::isAlive).flatMap(p -> p.info().command()).isPresent());
        } finally {
            child.ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    @Test
    void orphanHoldingAgentPipesCannotKeepTheDiagnosticSlot() throws Exception {
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            var process = request.start(List.of("-c", "sleep 7 & sleep 0.3; exit 1"), Map.of());
            try (var stdout = NativeMcpProcess.stdout(process)) {
                stdout.readLine();
            }
            throw new java.io.IOException("Agent exited before responding");
        });
        var outcome = diagnose(true, Duration.ofSeconds(4), "bash", false, Map.of());
        assertEquals("AGENT_STATUS", outcome.stage());
        assertFalse(Files.exists(root.get()));
    }

    @Test
    void cleanupDoesNotWaitForAnUninterruptibleReader() throws Exception {
        var inputClosed = new CompletableFuture<Void>();
        var ready = new CompletableFuture<Void>();
        var timeout = Duration.ofSeconds(2);
        when(probe.diagnose(any())).thenAnswer(call -> {
            root.set(call.<AgentMcpProbe.Request>getArgument(0).workspace());
            ready.complete(null);
            inputClosed.join();
            return McpDiagnosticResult.connected();
        });
        var result = CompletableFuture.supplyAsync(() -> {
            try { return diagnose(true, timeout, "codex-acp", false, Map.of()); }
            catch (Exception ex) { throw new AssertionError(ex); }
        });
        try {
            ready.get(3, TimeUnit.SECONDS);
            assertEquals("TIMEOUT", result.get(4, TimeUnit.SECONDS).stage());
            assertFalse(Files.exists(root.get()));
        } finally {
            inputClosed.complete(null);
        }
    }

    @Test
    void stopsProcessAndRemovesDirectoryOnTimeout() throws Exception {
        AtomicReference<Process> started = new AtomicReference<>();
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            var process = request.start(List.of("60"), Map.of());
            started.set(process);
            process.waitFor();
            return McpDiagnosticResult.connected();
        });
        var result = diagnose(true, Duration.ofSeconds(2), "sleep", false, Map.of());
        assertEquals("TIMEOUT", result.stage());
        assertFalse(started.get().isAlive());
        assertFalse(Files.exists(root.get()));
    }
}
