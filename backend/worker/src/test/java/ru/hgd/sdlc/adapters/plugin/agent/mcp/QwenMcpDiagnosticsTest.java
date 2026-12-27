package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QwenMcpDiagnosticsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    @TempDir Path workspace;

    @BeforeEach
    void prepare() throws Exception {
        when(request.agent()).thenReturn("qwen");
        when(request.serverName()).thenReturn("target");
        when(request.workspace()).thenReturn(workspace);
        when(request.remaining()).thenReturn(Duration.ofSeconds(5));
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid",
                 "auth":{"type":"BEARER","token":{"kind":"PLAIN","value":"literal"}}}}
                """);
        when(request.setting()).thenReturn(new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()));
    }

    private McpDiagnosticResult check(Object... results) throws Exception {
        var replies = new String[results.length + 2];
        var init = Map.of("protocolVersion", 1, "agentInfo", Map.of("name", "qwen-code"),
                "agentCapabilities", Map.of("mcpCapabilities", Map.of("http", true)));
        replies[0] = json.writeValueAsString(Map.of("id", 1, "result", init));
        replies[1] = json.writeValueAsString(Map.of("id", 2, "result", Map.of("sessionId", "ours")));
        for (int i = 0; i < results.length; i++) {
            var frame = json.createObjectNode().put("jsonrpc", "2.0").put("id", i + 3);
            if (results[i] instanceof Integer code) frame.putObject("error").put("code", code).put("message", "fixture-secret");
            else frame.set("result", json.valueToTree(results[i]));
            replies[i + 2] = json.writeValueAsString(frame);
        }
        return NativeAgentMcpProbeTest.runAgent(request, replies);
    }

    private ObjectNode status(String state) {
        var result = json.createObjectNode().put("sessionId", "ours");
        result.putObject("mcp").put("initialized", true).put("discoveryState", "completed")
                .putArray("servers").addObject().put("name", "target").put("configOrigin", "runtime").put("mcpStatus", state);
        return result;
    }

    @Test
    void gigacodeUsesOnlyItsOwnTemporaryHistory() throws Exception {
        when(request.agent()).thenReturn("gigacode");
        check(status("connected"));
        verify(request).start(argThat(env -> env.size() == 1
                && Path.of(env.get("GIGACODE_RUNTIME_DIR")).startsWith(workspace)));
    }

    @Test
    void waitsForSessionDiscoveryWithoutStartingTheWorkspaceServerOrSendingAPrompt() throws Exception {
        var pending = status("disconnected");
        pending.withObject("/mcp").put("discoveryState", "in_progress");
        assertTrue(check(pending, status("connected")).success());
        verify(request).start(argThat(env -> Path.of(env.get("QWEN_RUNTIME_DIR")).startsWith(workspace)
                && env.size() == 1 && !env.containsValue("literal")));
        try (var frames = json.readerFor(JsonNode.class).<JsonNode>readValues(workspace.resolve("requests").toFile())) {
            var sent = frames.readAll();
            assertEquals(List.of("initialize", "session/new", "qwen/status/session/resources", "qwen/status/session/resources"),
                    sent.stream().map(frame -> frame.path("method").asText()).toList());
            assertEquals("ours", sent.getLast().at("/params/sessionId").asText());
            assertEquals("Bearer literal", sent.get(1).at("/params/mcpServers/0/headers/0/value").asText());
        }
    }

    @Test
    void rejectsConnectedServerFromAnotherSession() throws Exception {
        assertFalse(check(status("connected").put("sessionId", "other")).success());
    }

    @Test
    void rejectsConnectedServerFromSettings() throws Exception {
        var response = status("connected");
        response.withObject("/mcp/servers/0").put("configOrigin", "workspace_settings");
        assertFalse(check(response).success());
    }

    @Test
    void authenticationFailureTakesPrecedenceOverConnectedStatus() throws Exception {
        var response = status("connected");
        response.withObject("/mcp/servers/0").put("requiresAuth", true);
        assertEquals("AUTH_REQUIRED", check(response).errorCode());
    }

    @Test
    void doesNotReturnRawAgentErrors() throws Exception {
        var result = check(-32099);
        assertEquals("AGENT_STATUS", result.stage());
        assertNull(result.error());
    }

    @Test
    void cannotConfirmConnectionWithoutSessionResourceStatus() throws Exception {
        assertEquals("UNSUPPORTED_VERSION", check(-32601).errorCode());
    }
}
