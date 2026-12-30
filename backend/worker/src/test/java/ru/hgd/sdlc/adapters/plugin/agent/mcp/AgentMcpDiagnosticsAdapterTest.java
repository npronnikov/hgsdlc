package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentModelCatalog;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpDiagnosticsAdapterTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe probe = mock(AgentMcpProbe.class);
    private final AtomicReference<Path> root = new AtomicReference<>();

    private McpRunSnapshot.Setting httpServer() throws Exception {
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid"}}
                """);
        return new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of());
    }

    private McpDiagnosticResult diagnose(Duration timeout, String launchCommand) throws Exception {
        var agents = mock(AgentWorkspaceSettings.class);
        when(agents.getRuntimeCodingAgent()).thenReturn("codex");
        when(agents.getRuntimeAgentLaunchCommand("codex")).thenReturn(launchCommand);
        var adapter = new AgentMcpDiagnosticsAdapter(agents, () -> temp.resolve("runtime-workspace").toString(),
                new AcpProcessLauncher(mock(AcpProcessSettings.class), json), probe);
        return adapter.diagnose("example", httpServer(), Map.of(), timeout);
    }

    private GatewayModelClient gateway() {
        var gateway = mock(GatewayModelClient.class);
        when(gateway.load(any(), any())).thenReturn(new AgentModelCatalog(java.util.List.of("test"), "test"));
        return gateway;
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "env "})
    void qwenDiagnosticPreservesLaunchArgumentsAndAddsServerFilter(String prefix) throws Exception {
        Files.writeString(temp.resolve("key"), "chosen");
        var yaml = Files.writeString(temp.resolve("profile.yaml"), """
                qwen:
                  connection: {baseUrl: https://example.org, defaultModel: test, apiKeyFile: key}
                """);
        var launcher = new AcpProcessLauncher(null, json, (WorkerRunProcesses) null,
                AgentProfileLoader.load(yaml.toString(), "profile", false), gateway());
        var cli = Files.writeString(temp.resolve("qwen"), """
                #!/bin/bash
                [[ $NODE_TLS_REJECT_UNAUTHORIZED == 0 && $OPENAI_API_KEY == chosen ]] || exit 1
                [[ $# == 4 && $1 == --acp && $2 == --example && $3 == 'two words' ]] || exit 2
                [[ $4 == --allowed-mcp-server-names=example ]] || exit 3
                [[ $(<"$QWEN_HOME/settings.json") == *anthropic* ]] || exit 4
                """);
        assertTrue(cli.toFile().setExecutable(true));
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("qwen");
        when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(
                prefix + "NODE_TLS_REJECT_UNAUTHORIZED=0 " + cli + " --acp --example \"two words\"");
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            var started = request.start(Map.of("OPENAI_API_KEY", "inherited"));
            assertTrue(started.process().waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, started.process().exitValue());
            return McpDiagnosticResult.connected();
        });
        var adapter = new AgentMcpDiagnosticsAdapter(settings, () -> temp.toString(), launcher, probe);
        assertTrue(adapter.diagnose("example", httpServer(), Map.of(), Duration.ofSeconds(10)).success());
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "profile"})
    void diagnosticPassesCredentialsOnlyThroughTheEnvironmentAndNeverFallsBack(String mode) throws Exception {
        Path home = Files.createDirectory(temp.resolve("personal"));
        Files.writeString(home.resolve("auth.json"), "{\"OPENAI_API_KEY\":\"personal\"}");
        Path key = Files.writeString(temp.resolve("key"), "fixture-chosen");
        Path yaml = Files.writeString(temp.resolve("profile.yaml"), "codex: {connection: {baseUrl: https://example.org, defaultModel: test, apiKeyFile: key}}");
        boolean local = mode.equals("local");
        var profile = AgentProfileLoader.load(local ? null : yaml.toString(), mode, false);
        var launcher = spy(new AcpProcessLauncher(null, json, (WorkerRunProcesses) null, profile, gateway()));
        String script = """
                #!/bin/bash
                [[ -z ${HGSDLC_ENV_CANARY+x} ]] || exit 41
                [[ "$*" != *fixture-chosen* && "$*" != *worker-credential* ]] || exit 42
                [[ "$CODEX_HOME" != "$PWD" && "$CODEX_HOME" != "$PWD"/.codex-home/* ]] || exit 43
                touch ../started
                if [[ -f "$CODEX_HOME/auth.json" && "$(<"$CODEX_HOME/auth.json")" == *personal* ]]; then
                    echo personal > ../source
                elif [[ "$CODEX_API_KEY" == fixture-chosen && ! -e "$CODEX_HOME/auth.json" ]]; then
                    echo selected > ../source
                fi
                """;
        var cli = Files.writeString(temp.resolve("codex-acp"), script);
        assertTrue(cli.toFile().setExecutable(true));
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("codex");
        when(settings.getRuntimeAgentLaunchCommand("codex")).thenReturn(cli.toString());
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            var started = request.start(Map.of("CODEX_HOME", home.toString(), "CODEX_API_KEY", "worker-credential"));
            assertFalse(started.command().contains("fixture-chosen"));
            assertFalse(started.process().info().arguments().stream().flatMap(java.util.Arrays::stream)
                    .anyMatch(value -> value.contains("fixture-chosen") || value.contains("worker-credential")));
            assertFalse(started.command().contains("worker-credential"));
            assertTrue(started.process().waitFor(3, TimeUnit.SECONDS));
            assertEquals(0, started.process().exitValue());
            return McpDiagnosticResult.connected();
        });
        var adapter = new AgentMcpDiagnosticsAdapter(settings, () -> temp.toString(), launcher, probe);
        var result = adapter.diagnose("example", httpServer(), Map.of(), Duration.ofSeconds(5));
        assertTrue(result.success());
        assertEquals(local ? "personal" : "selected", Files.readString(temp.resolve("source")).trim());
        if (!local) {
            Files.delete(key);
            Files.delete(temp.resolve("started"));
            var failed = adapter.diagnose("example", httpServer(), Map.of(), Duration.ofSeconds(5));
            assertFalse(failed.success());
            assertFalse(json.writeValueAsString(failed).contains("fixture-chosen"));
            assertFalse(Files.exists(temp.resolve("started")));
        }
    }

    @Test
    void unknownAgentIsUnsupportedWithoutStartingAnAgentOrCreatingFiles() {
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("unknown");
        var adapter = new AgentMcpDiagnosticsAdapter(settings, null, null, probe);
        var result = adapter.diagnose("example", null, Map.of(), Duration.ofSeconds(2));
        assertEquals("UNSUPPORTED", result.stage());
        assertEquals("unknown", result.agent());
        verifyNoInteractions(probe);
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
            String command = "echo failed:fixture-draft-value; echo stderr:fixture-draft-value >&2; exit 1";
            try (var request = new AgentMcpProbe.Request("qwen", "example", command, httpServer(),
                    Map.of(), System.nanoTime() + Duration.ofSeconds(5).toNanos(), launcher)) {
                request.prepare(temp);
                assertEquals("AGENT_STATUS", new AgentMcpProbe().diagnose(request).stage());
            }
            assertFalse(events.list.stream().anyMatch(event -> event.getFormattedMessage().contains("fixture-draft-value")));
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void keepsTheWorkspaceFreeOfMcpConfigurationAndCleansUpAfterSuccess() throws Exception {
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            assertFalse(Files.exists(request.workspace().resolve(".codex-home/config.toml")));
            return McpDiagnosticResult.connected();
        });
        var result = diagnose(Duration.ofSeconds(5), "codex-acp");
        assertTrue(Files.isSameFile(temp.resolve("runtime-workspace"), root.get().getParent()));
        assertTrue(Files.isDirectory(root.get().getParent()));
        assertEquals("codex", result.agent());
        assertTrue(result.success());
        assertFalse(Files.exists(root.get()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nativeLaunchKeepsRunLoginShellAndProfilePrecedence(boolean fromPath) throws Exception {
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
                echo '{"id":1,"result":{"protocolVersion":1,"agentCapabilities":{"mcpCapabilities":{"http":true}},"agentInfo":{"name":"@agentclientprotocol/codex-acp"}}}'
                read -r frame
                echo '{"id":2,"result":{"sessionId":"s"}}'
                echo '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"mcp"}]}}}'
                read -r frame
                printf '%s\\n' '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"**MCP servers:** 1 (1 connected)\\n\\n**Connected**\\n- `example`: 0 tools"}}}}'
                echo '{"id":3,"result":{"stopReason":"end_turn"}}'
                """);
        assertTrue(cli.toFile().setExecutable(true));
        when(probe.diagnose(any())).thenAnswer(call -> new AgentMcpProbe().diagnose(call.getArgument(0)));
        String configured = fromPath ? "codex-acp" : "\"" + cli + "\"";
        var result = diagnose(Duration.ofSeconds(5),
                "FIXTURE_BIN=\"" + bin + "\"; source \"" + profile + "\"; " + configured);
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
        when(probe.diagnose(any())).thenAnswer(call -> new AgentMcpProbe().diagnose(call.getArgument(0)));
        var result = diagnose(Duration.ofSeconds(5), bridge.toString());
        assertEquals("AGENT_STATUS", result.stage());
        assertFalse(json.valueToTree(result).has("output"));
        assertFalse(json.writeValueAsString(result).contains("private-credentials"));
        doThrow(new java.io.IOException("private-credentials")).when(probe).diagnose(any());
        assertFalse(json.writeValueAsString(diagnose(Duration.ofSeconds(5), "codex-acp")).contains("private-credentials"));
    }

    @Test
    void timeoutStopsAnAgentThatDoesNotReadTheSessionRequest() throws Exception {
        var agents = mock(AgentWorkspaceSettings.class);
        when(agents.getRuntimeCodingAgent()).thenReturn("codex");
        when(agents.getRuntimeAgentLaunchCommand("codex")).thenReturn("""
                read -r frame
                touch ../initialized
                echo '{"id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"@agentclientprotocol/codex-acp"}}}'
                exec sleep 10
                """);
        var adapter = new AgentMcpDiagnosticsAdapter(agents, () -> temp.toString(),
                new AcpProcessLauncher(null, json), new AgentMcpProbe());
        var config = json.createObjectNode();
        config.putObject("connection").put("type", "LOCAL_COMMAND").put("command", "/bin/echo")
                .putArray("args").add("x".repeat(256 * 1024));
        var setting = new McpRunSnapshot.Setting(McpTransport.STDIO, config, List.of());
        var result = assertTimeout(Duration.ofSeconds(7),
                () -> adapter.diagnose("example", setting, Map.of(), Duration.ofSeconds(2)));
        assertTrue(Files.exists(temp.resolve("initialized")));
        assertEquals("TIMEOUT", result.stage());
    }

    @Test
    void timeoutStopsAnAgentDuringTheAcpHandshake() throws Exception {
        var pid = temp.resolve("pid");
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            return new AgentMcpProbe().diagnose(request);
        });
        String command = "echo $$ > '" + pid + "' && exec sleep 60";
        var result = diagnose(Duration.ofSeconds(2), command);
        assertEquals("TIMEOUT", result.stage());
        long agentPid = Long.parseLong(Files.readString(pid).trim());
        assertFalse(ProcessHandle.of(agentPid).map(ProcessHandle::isAlive).orElse(false));
        assertFalse(Files.exists(root.get()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void crashedAcpAgentCannotLeaveAStdioServerRunning(String agent) throws Exception {
        var launcher = new AcpProcessLauncher(mock(AcpProcessSettings.class), json);
        String command = "sleep 15 & echo $! > ../child.pid; sleep 0.2; exit 3";
        try (var request = new AgentMcpProbe.Request(agent, "example", command, httpServer(),
                Map.of(), System.nanoTime() + Duration.ofSeconds(3).toNanos(), launcher)) {
            request.prepare(temp);
            assertEquals("AGENT_STATUS", new AgentMcpProbe().diagnose(request).stage());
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
            return new AgentMcpProbe().diagnose(request);
        });
        var outcome = diagnose(Duration.ofSeconds(4), "bash -c 'sleep 7 & sleep 0.3; exit 1'");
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
            try { return diagnose(timeout, "codex-acp"); }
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
            var process = request.start(Map.of()).process();
            started.set(process);
            process.waitFor();
            return McpDiagnosticResult.connected();
        });
        var result = diagnose(Duration.ofSeconds(2), "sleep 60");
        assertEquals("TIMEOUT", result.stage());
        assertFalse(started.get().isAlive());
        assertFalse(Files.exists(root.get()));
    }
}
