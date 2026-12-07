package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.SettingsService;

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
    private static final String TOOLS = STATUS + "/tools";
    private static final String RESTART = "qwen/control/workspace/mcp/restart";
    private final ObjectMapper json = new ObjectMapper();
    private final AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    private final AcpProcessLauncher.StartedAcpProcess process =
            new AcpProcessLauncher.StartedAcpProcess("qwen --acp", null, connection);
    private final Duration timeout = Duration.ofSeconds(5);
    @TempDir Path temp;
    private Path workspace;
    private QwenMcpDiagnostics diagnostics;

    @BeforeEach
    void prepare() throws Exception {
        workspace = Files.createDirectory(temp.resolve("workspace"));
        Path originalHome = Files.createDirectory(temp.resolve("original-qwen"));
        Files.writeString(originalHome.resolve("settings.json"), """
                // Qwen accepts comments in settings.json.
                {"security":{"auth":{"selectedType":"openai"}},"model":{"name":"fixture"},
                 "mcpServers":{"unrelated":{"command":"unrelated"}},
                 "modelProviders":{"openai":[{"id":"fixture","envKey":"FIXTURE_KEY"}]},
                 "env":{"FIXTURE_KEY":"test-only","UNRELATED":"foreign"}}
                """);
        when(request.agent()).thenReturn("qwen");
        when(request.serverName()).thenReturn("target");
        when(request.workspace()).thenReturn(workspace);
        when(request.environment()).thenReturn(Map.of("QWEN_HOME", originalHome.toString(), "MCP_KEY", "fixture"));
        when(request.remaining()).thenReturn(timeout);
        when(request.startAcp(anyMap()))
                .thenAnswer(invocation -> {
                    Map<String, String> env = invocation.getArgument(0);
                    Path home = Path.of(env.get("QWEN_HOME"));
                    assertTrue(home.startsWith(workspace));
                    assertTrue(Path.of(env.get("QWEN_RUNTIME_DIR")).startsWith(workspace));
                    assertEquals("fixture", env.get("MCP_KEY"));
                    var settings = json.readTree(home.resolve("settings.json").toFile());
                    assertEquals("openai", settings.at("/security/auth/selectedType").asText());
                    assertEquals("test-only", settings.at("/env/FIXTURE_KEY").asText());
                    assertFalse(settings.path("env").has("UNRELATED"));
                    assertFalse(settings.has("mcpServers"));
                    return process;
                });
        diagnostics = new QwenMcpDiagnostics(json);
    }

    private void status(String... servers) throws Exception {
        var statuses = java.util.Arrays.stream(servers)
                .map(server -> "{\"initialized\":true,\"servers\":[" + server + "]}").toList();
        var stub = when(connection.extension(eq(STATUS), anyMap(), eq(timeout)));
        for (String value : statuses) stub = stub.thenReturn(json.readTree(value));
    }

    @Test
    void pendingApprovalStopsBeforeRestartOrToolsAndCleansUp() throws Exception {
        status("""
                {"name":"target","status":"warning","mcpStatus":"disconnected","approvalState":"pending"}
                """);
        var result = diagnostics.diagnose(request);
        assertFalse(result.success());
        assertEquals("APPROVAL", result.stage());
        assertTrue(result.error().contains("pending"));
        verify(connection).newSession(workspace, timeout);
        verify(connection, never()).extension(eq(RESTART), anyMap(), any());
        verify(connection, never()).extension(eq(TOOLS), anyMap(), any());
        verify(request).stopAcp(process);
    }

    @Test
    void restartsOnlyNamedDisconnectedServerAndCountsItsTools() throws Exception {
        status("""
                {"name":"other","mcpStatus":"connected"},{"name":"target","mcpStatus":"disconnected","status":"warning"}
                ""","""
                {"name":"target","mcpStatus":"connected","status":"ok"}
                """);
        when(connection.extension(eq(TOOLS), argThat(p -> "target".equals(p.get("serverName"))), eq(timeout)))
                .thenReturn(json.readTree("""
                        {"serverName":"target","initialized":true,"acpChannelLive":true,"tools":[{"name":"alpha"}]}
                        """));
        var result = diagnostics.diagnose(request);
        assertTrue(result.success());
        assertEquals(1, result.toolCount());
        verify(connection).extension(eq(RESTART), argThat(p -> "target".equals(p.get("serverName"))), eq(timeout));
        verify(request).stopAcp(process);
    }

    @Test
    void staleToolInventoryCannotProduceSuccess() throws Exception {
        status("""
                {"name":"target","mcpStatus":"connected","status":"ok"}
                """);
        when(connection.extension(eq(TOOLS), anyMap(), eq(timeout))).thenReturn(json.readTree("""
                {"serverName":"target","initialized":true,"acpChannelLive":false,"tools":[]}
                """));
        assertFalse(diagnostics.diagnose(request).success());
        verify(request).stopAcp(process);
    }

    @Test
    void rawAgentErrorStaysInDiagnosticOutput() throws Exception {
        when(connection.extension(eq(STATUS), anyMap(), eq(timeout))).thenThrow(new AcpRuntimeException(
                "ACP_REQUEST_FAILED", "agent error includes fixture-secret", Map.of(
                        "agent_error_code", -32099, "agent_error_message", "fixture-secret")));
        var result = diagnostics.diagnose(request);
        assertEquals("AGENT_STATUS", result.stage());
        assertFalse(result.error().contains("fixture-secret"));
        verify(request).recordOutput(argThat(output -> output.toString().contains("fixture-secret")));
        verify(request).stopAcp(process);
    }

    @Test
    void earlyAcpExitPreservesAgentStderrAndExitCodeInDiagnosticOutput() throws Exception {
        String command = "printf '%010000d' 0 >&2; echo 'could not initialize fixture' >&2; exit 42";
        var settings = mock(SettingsService.class);
        var realLauncher = new AcpProcessLauncher(settings, json);
        try (var realRequest = new AgentMcpProbe.Request("qwen", "target", command, workspace, List.of(),
                request.environment(), System.nanoTime() + timeout.toNanos(), realLauncher)) {
            var ex = assertThrows(AcpRuntimeException.class, () -> new QwenMcpDiagnostics(json).diagnose(realRequest));
            assertFalse(ex.getMessage().contains("could not initialize fixture"));
            assertNotNull(realRequest.output());
            assertTrue(realRequest.output().contains("42"));
            assertTrue(realRequest.output().endsWith("could not initialize fixture"));
            assertTrue(realRequest.output().length() < 8300);
        }
    }

    @Test
    void olderQwenWithoutStatusExtensionReportsUnsupported() throws Exception {
        when(connection.agentInfo()).thenReturn(json.readTree("""
                {"name":"qwen-code","version":"0.14.0"}
                """));
        when(request.launchCommand()).thenReturn("qwen --acp");
        when(connection.extension(eq(STATUS), anyMap(), eq(timeout))).thenThrow(new AcpRuntimeException(
                "ACP_REQUEST_FAILED", "method not found", Map.of("agent_error_code", -32601)));
        var result = diagnostics.diagnose(request);
        assertEquals("UNSUPPORTED", result.stage());
        verify(request, never()).start(anyList(), anyMap());
        verify(request).stopAcp(process);
    }
}
