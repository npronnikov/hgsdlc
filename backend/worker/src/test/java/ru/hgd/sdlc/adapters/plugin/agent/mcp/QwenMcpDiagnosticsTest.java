package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QwenMcpDiagnosticsTest {
    private static final String STATUS = "qwen/status/workspace/mcp";
    private static final String MANAGE = "qwen/control/workspace/mcp/manage";
    private static final String RESTART = "qwen/control/workspace/mcp/restart";
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    private final Process process = mock(Process.class);
    private final QwenMcpDiagnostics diagnostics = new QwenMcpDiagnostics(json);
    private final Duration timeout = Duration.ofSeconds(5);
    @TempDir Path temp;
    private Path workspace;
    private List<JsonNode> sent;

    @BeforeEach
    void prepare() throws Exception {
        workspace = Files.createDirectory(temp.resolve("workspace"));
        when(request.agent()).thenReturn("qwen");
        when(request.serverName()).thenReturn("target");
        when(request.workspace()).thenReturn(workspace);
        when(request.remaining()).thenReturn(timeout);
        when(request.start(eq(List.of()), anyMap())).thenAnswer(invocation -> {
            Map<String, String> env = invocation.getArgument(1);
            Path home = Path.of(env.get("QWEN_HOME"));
            assertTrue(home.startsWith(workspace));
            assertEquals(home.resolve("mcpApprovals.json"), Path.of(env.get("QWEN_CODE_MCP_APPROVALS_PATH")));
            assertTrue(Path.of(env.get("QWEN_RUNTIME_DIR")).startsWith(workspace));
            assertFalse(env.containsKey("HOME"));
            assertFalse(env.containsKey("MCP_KEY"));
            assertFalse(Files.exists(home.resolve("settings.json")));
            assertFalse(Files.exists(home.resolve("oauth_creds.json")));
            return process;
        });
    }

    private McpDiagnosticResult check(Object... results) throws Exception {
        var input = new ByteArrayOutputStream();
        var output = new ByteArrayOutputStream();
        var init = Map.of("protocolVersion", 1, "agentInfo", Map.of("name", "qwen-code"));
        input.write(json.writeValueAsBytes(Map.of("id", 1, "result", init)));
        input.write('\n');
        for (int i = 0; i < results.length; i++) {
            var frame = json.createObjectNode().put("jsonrpc", "2.0").put("id", i + 2);
            if (results[i] instanceof Integer code) frame.putObject("error").put("code", code).put("message", "fixture-secret");
            else frame.set("result", json.valueToTree(results[i]));
            input.write(json.writeValueAsBytes(frame));
            input.write('\n');
        }
        when(process.getInputStream()).thenReturn(new ByteArrayInputStream(input.toByteArray()));
        when(process.getOutputStream()).thenReturn(output);
        var result = diagnostics.diagnose(request);
        try (var frames = json.readerFor(JsonNode.class).<JsonNode>readValues(output.toByteArray())) {
            sent = frames.readAll();
        }
        assertTrue(sent.stream().allMatch(frame -> "2.0".equals(frame.path("jsonrpc").asText())));
        return result;
    }

    private ObjectNode status(String state) {
        var result = json.createObjectNode().put("initialized", true);
        result.putArray("servers").addObject().put("name", "target").put("mcpStatus", state);
        return result;
    }

    private void assertMethods(String... methods) {
        assertEquals(List.of(methods), sent.stream().map(frame -> frame.path("method").asText()).toList());
    }

    @Test
    void pendingApprovalStopsBeforeRestartOrToolsAndCleansUp() throws Exception {
        var pending = status("disconnected");
        pending.withObject("/servers/0").put("approvalState", "pending");
        var result = check(pending);
        assertFalse(result.success());
        assertFalse(result.approvalAvailable());
        assertEquals("APPROVAL_PENDING", result.errorCode());
        assertMethods("initialize", STATUS);
    }

    @Test
    void approvesOnlyTheNamedQwenServerInTheConfirmedDiagnosticWorkspace() throws Exception {
        var pending = status("disconnected");
        pending.withObject("/servers/0").put("approvalState", "pending").put("configOrigin", "workspace_settings");
        pending.put("workspaceCwd", workspace.toRealPath().toString());
        assertTrue(check(pending).approvalAvailable());
        assertMethods("initialize", STATUS);

        when(request.approveForThisCheck()).thenReturn(true);
        pending.put("workspaceCwd", temp.toRealPath().toString());
        assertEquals("APPROVAL_DENIED", check(pending).errorCode());
        assertMethods("initialize", STATUS);

        pending.put("workspaceCwd", workspace.toRealPath().toString());
        when(request.agent()).thenReturn("gigacode");
        assertEquals("APPROVAL_DENIED", check(pending).errorCode());
        assertMethods("initialize", STATUS);

        when(request.agent()).thenReturn("qwen");
        var approved = Map.of("ok", true, "serverName", "target", "action", "approve");
        assertTrue(check(pending, approved, status("connected")).success());
        assertMethods("initialize", STATUS, MANAGE, STATUS);
        assertEquals(json.valueToTree(Map.of("cwd", workspace.toString(), "serverName", "target", "action", "approve")),
                sent.get(2).path("params"));
    }

    @Test
    void restartsOnlyNamedDisconnectedServerAndChecksConnection() throws Exception {
        var disconnected = status("disconnected");
        disconnected.withArray("/servers").insertObject(0).put("name", "other").put("mcpStatus", "connected");
        assertTrue(check(disconnected, Map.of(), status("connected")).success());
        assertMethods("initialize", STATUS, RESTART, STATUS);
        assertEquals("target", sent.get(2).at("/params/serverName").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void connectedFinishesWithoutQueryingTools(String agent) throws Exception {
        when(request.agent()).thenReturn(agent);
        assertTrue(diagnostics.supports(agent));
        assertTrue(check(status("connected")).success());
        assertMethods("initialize", STATUS);
        assertEquals(workspace.toString(), sent.getLast().at("/params/cwd").asText());
    }

    @Test
    void authenticationFailureTakesPrecedenceOverConnectedStatus() throws Exception {
        var connected = status("connected");
        connected.withObject("/servers/0").put("requiresAuth", true);
        assertEquals("AUTH_REQUIRED", check(connected).errorCode());
        assertMethods("initialize", STATUS);
    }

    @Test
    void doesNotReturnRawAgentErrors() throws Exception {
        var result = check(-32099);
        assertEquals("AGENT_STATUS", result.stage());
        assertNull(result.error());
        assertMethods("initialize", STATUS);
    }

    @Test
    void olderQwenWithoutStatusExtensionReportsUnsupported() throws Exception {
        var result = check(-32601);
        assertEquals("UNSUPPORTED", result.stage());
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertMethods("initialize", STATUS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"~/.local/bin/qwen --acp", "$HOME/.local/bin/qwen --acp"})
    void resolvesRuntimeCommandFromTheSameProfileAsRun(String command) throws Exception {
        var bin = Files.createDirectories(temp.resolve(".local/bin"));
        var cli = Files.writeString(bin.resolve("qwen"), """
                #!/bin/sh
                [ "$1" = --acp ] || exit 1
                echo "Starting diagnostic CLI"
                read -r frame
                printf '%s\\n' "$frame" > init.json
                echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
                read -r frame
                echo '{"jsonrpc":"2.0","id":2,"result":{"initialized":true,"servers":[{"name":"target","mcpStatus":"connected"}]}}'
                """);
        assertTrue(cli.toFile().setExecutable(true));
        var profile = Files.writeString(temp.resolve("profile"), "export HOME=\"$TEST_HOME\"");
        var env = Map.of("BASH_ENV", profile.toString(), "TEST_HOME", temp.toString());
        var settings = mock(SettingsService.class);
        when(settings.getRuntimeAgentLaunchCommand("qwen")).thenReturn(command);
        var launcher = new AcpProcessLauncher(settings, json);
        var run = launcher.start("qwen", workspace, java.util.UUID.randomUUID(), List.of(), env, timeout);
        launcher.stop(run);
        try (var check = new AgentMcpProbe.Request("qwen", "target", command, workspace, List.of(),
                env, System.nanoTime() + timeout.toNanos(), launcher)) {
            assertTrue(diagnostics.diagnose(check).success());
            var init = json.readTree(Files.readString(workspace.resolve("init.json")));
            assertEquals(1, init.at("/params/protocolVersion").asInt());
            assertEquals(json.createObjectNode(), init.at("/params/clientCapabilities"));
        }
    }

    @Test
    void earlyAcpExitDoesNotRevealStderr() throws Exception {
        String command = "printf '%010000d' 0 >&2; echo 'could not initialize fixture' >&2; exit 42";
        var settings = mock(SettingsService.class);
        var realLauncher = new AcpProcessLauncher(settings, json);
        try (var realRequest = new AgentMcpProbe.Request("qwen", "target", command, workspace, List.of(),
                Map.of(), System.nanoTime() + timeout.toNanos(), realLauncher)) {
            var ex = assertThrows(IOException.class, () -> diagnostics.diagnose(realRequest));
            assertFalse(ex.getMessage().contains("could not initialize fixture"));
        }
    }
}
