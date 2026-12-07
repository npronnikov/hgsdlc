package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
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

class GigacodeMcpDiagnosticsTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final AcpClientSideConnection connection = mock(AcpClientSideConnection.class);
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    private final AcpProcessLauncher.StartedAcpProcess process =
            new AcpProcessLauncher.StartedAcpProcess("gigacode --acp", null, connection);
    private final Duration timeout = Duration.ofSeconds(5);
    private GigacodeMcpDiagnostics probe;

    @BeforeEach
    void prepare() throws Exception {
        Path original = Files.createDirectory(temp.resolve("operator"));
        Files.writeString(original.resolve("settings.json"), """
                {"security":{"auth":{"selectedType":"fixture"}},"mcpServers":{"unrelated":{"command":"other"}}}
                """);
        Files.createDirectory(original.resolve(".protected-storage"));
        Files.writeString(original.resolve(".protected-storage/mcp-oauth-tokens-v2.json"), "{}");
        Path workspace = Files.createDirectory(temp.resolve("workspace"));
        when(request.workspace()).thenReturn(workspace);
        when(request.agent()).thenReturn("gigacode");
        when(connection.agentInfo()).thenReturn(json.createObjectNode().put("name", "gigacode"));
        when(request.serverName()).thenReturn("target");
        when(request.cliArgs()).thenReturn(List.of());
        when(request.remaining()).thenReturn(timeout);
        when(request.environment()).thenReturn(Map.of("GIGACODE_HOME", original.toString(), "MCP_KEY", "fixture"));
        when(request.startAcp(anyMap()))
                .thenAnswer(invocation -> {
                    Map<String,String> environment = invocation.getArgument(0);
                    Path home = Path.of(environment.get("GIGACODE_HOME"));
                    assertTrue(home.startsWith(workspace));
                    assertEquals(home.toString(), environment.get("QWEN_HOME"));
                    var settings = json.readTree(home.resolve("settings.json").toFile());
                    assertEquals("fixture", settings.at("/security/auth/selectedType").asText());
                    assertFalse(settings.has("mcpServers"));
                    assertTrue(Files.isRegularFile(home.resolve(".protected-storage/mcp-oauth-tokens-v2.json")));
                    assertEquals("fixture", environment.get("MCP_KEY"));
                    return process;
                });
        probe = new GigacodeMcpDiagnostics(json);
    }

    private ObjectNode pendingStatus() throws Exception {
        var status = (ObjectNode) json.readTree("""
                {"initialized":true,"servers":[{"name":"target","mcpStatus":"disconnected",
                "configOrigin":"workspace_settings","approvalState":"pending"}]}
                """);
        return status.put("workspaceCwd", request.workspace().toRealPath().toString());
    }

    @Test
    void readsGatedServerStatusWithoutStartingAConversation() throws Exception {
        var pending = pendingStatus();
        when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout))).thenReturn(pending);
        var result = probe.diagnose(request);
        assertEquals("APPROVAL", result.stage());
        assertTrue(result.error().contains("GigaCode"));
        assertTrue(result.approvalAvailable());
        verify(connection, never()).extension(eq("qwen/control/workspace/mcp/manage"), any(), any());
        verify(connection, never()).newSession(any(), any());
        verify(request).stopAcp(process);
    }

    @Test
    void explicitApprovalUsesOnlyThePendingWorkspaceServerAndThenReadsInventory() throws Exception {
        when(request.approveForThisCheck()).thenReturn(true);
        var status = pendingStatus();
        var connected = status.deepCopy();
        var server = (ObjectNode) connected.at("/servers/0");
        server.put("approvalState", "approved").put("mcpStatus", "connected");
        when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout)))
                .thenReturn(status, connected);
        var management = Map.of("cwd", request.workspace().toString(), "serverName", "target", "action", "approve");
        when(connection.extension("qwen/control/workspace/mcp/manage", management, timeout))
                .thenReturn(json.readTree("{\"serverName\":\"target\",\"ok\":true,\"action\":\"approve\"}"));
        when(connection.extension(eq("qwen/status/workspace/mcp/tools"), any(), eq(timeout))).thenReturn(json.readTree("""
                {"initialized":true,"acpChannelLive":true,"serverName":"target","tools":[{}]}
                """));
        assertEquals(1, probe.diagnose(request).toolCount());
        verify(connection).extension("qwen/control/workspace/mcp/manage", management, timeout);
        verify(connection, never()).newSession(any(), any());
        verify(request).stopAcp(process);
    }

    @Test
    void explicitApprovalPreservesRejectedDisabledAndUnknownScopeDecisions() throws Exception {
        when(request.approveForThisCheck()).thenReturn(true);
        for (String details : List.of(
                "\"configOrigin\":\"workspace_settings\",\"approvalState\":\"rejected\"",
                "\"configOrigin\":\"workspace_settings\",\"approvalState\":\"pending\",\"disabled\":true",
                "\"configOrigin\":\"user_settings\",\"approvalState\":\"pending\"",
                "\"approvalState\":\"pending\"")) {
            when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout))).thenReturn(
                    json.readTree("{\"initialized\":true,\"servers\":[{\"name\":\"target\","
                            + "\"mcpStatus\":\"disconnected\"," + details + "}]}"));
            var result = probe.diagnose(request);
            assertFalse(result.success());
            assertFalse(result.approvalAvailable());
        }
        verify(connection, never()).extension(eq("qwen/control/workspace/mcp/manage"), any(), any());
    }

    @Test
    void explicitApprovalRequiresTheGigaCodeIdentityAndActualDiagnosticWorkspace() throws Exception {
        when(request.approveForThisCheck()).thenReturn(true);
        var pending = pendingStatus();
        var otherWorkspace = pending.deepCopy().put("workspaceCwd", temp.resolve("other").toString());
        when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout)))
                .thenReturn(otherWorkspace, pending);
        assertFalse(probe.diagnose(request).approvalAvailable());
        when(connection.agentInfo()).thenReturn(json.createObjectNode().put("name", "qwen-code"));
        assertFalse(probe.diagnose(request).approvalAvailable());
        verify(connection, never()).extension(eq("qwen/control/workspace/mcp/manage"), any(), any());
    }

    @Test
    void passesOnlyTheVendorDecisionForTheExactWorkspaceAndServer() throws Exception {
        Path original = temp.resolve("operator");
        Path approvals = temp.resolve("custom-approvals.json");
        var source = json.createObjectNode();
        var decision = source.putObject(request.workspace().toString());
        decision.putObject("target").put("hash", "original-hash").put("status", "rejected");
        decision.putObject("other").put("hash", "other-hash").put("status", "approved");
        source.putObject(temp.resolve("other-project").toString())
                .putObject("target").put("hash", "different-hash").put("status", "approved");
        json.writeValue(approvals.toFile(), source);
        when(request.environment()).thenReturn(Map.of("GIGACODE_HOME", original.toString(),
                "QWEN_CODE_MCP_APPROVALS_PATH", approvals.toString(), "MCP_KEY", "fixture"));
        when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout)))
                .thenReturn(json.readTree("{\"initialized\":true,\"servers\":[]}"));
        probe.diagnose(request);
        var captor = ArgumentCaptor.<Map<String, String>>captor();
        verify(request).startAcp(captor.capture());
        Path snapshot = Path.of(captor.getValue().get("QWEN_CODE_MCP_APPROVALS_PATH"));
        assertTrue(snapshot.startsWith(request.workspace()));
        var copied = json.readTree(snapshot.toFile());
        assertEquals(1, copied.size());
        assertEquals(1, copied.path(request.workspace().toString()).size());
        assertEquals(decision.get("target"), copied.path(request.workspace().toString()).path("target"));
        assertEquals(source, json.readTree(approvals.toFile()));
    }

    @Test
    void shellProfileCannotRedirectTheEphemeralApprovalToOperatorStorage() throws Exception {
        Path original = temp.resolve("operator");
        Path profile = temp.resolve("profile");
        Files.writeString(profile, """
                export GIGACODE_HOME="$OPERATOR_HOME" QWEN_HOME="$OPERATOR_HOME"
                export QWEN_CODE_MCP_APPROVALS_PATH="$OPERATOR_HOME/mcpApprovals.json"
                """);
        when(request.environment()).thenReturn(Map.of("GIGACODE_HOME", original.toString(),
                "OPERATOR_HOME", original.toString(), "BASH_ENV", profile.toString()));
        when(request.launchCommand()).thenReturn("""
                printf '%s\\n' "$GIGACODE_HOME" "$QWEN_HOME" "$QWEN_CODE_MCP_APPROVALS_PATH" > observed-paths
                exit 42
                """);
        var realLauncher = new AcpProcessLauncher(mock(SettingsService.class), json);
        try (var realRequest = new AgentMcpProbe.Request("gigacode", "target", request.launchCommand(),
                request.workspace(), List.of(), request.environment(), System.nanoTime() + timeout.toNanos(), realLauncher)) {
            assertThrows(AcpRuntimeException.class, () -> probe.diagnose(realRequest));
        }
        var observed = Files.readAllLines(request.workspace().resolve("observed-paths"));
        Path isolated = Path.of(observed.getFirst());
        assertTrue(isolated.startsWith(request.workspace()));
        assertEquals(isolated.toString(), observed.get(1));
        assertEquals(isolated.resolve("mcpApprovals.json").toString(), observed.get(2));
    }

    @Test
    void unavailableStatusExtensionIsReportedWithoutFallback() throws Exception {
        when(connection.extension(eq("qwen/status/workspace/mcp"), any(), eq(timeout)))
                .thenThrow(new AcpRuntimeException("ACP_REQUEST_FAILED", "method not found", Map.of("agent_error_code", -32601)));
        assertEquals("UNSUPPORTED", probe.diagnose(request).stage());
        verify(request).stopAcp(process);
    }
}
