package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ClaudeMcpDiagnosticsTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    private AgentMcpProbe.Request request(String command) {
        return new AgentMcpProbe.Request("claude", "target", command, temp, List.of(), Map.of(),
                System.nanoTime() + Duration.ofSeconds(10).toNanos(), new AcpProcessLauncher(mock(SettingsService.class), json));
    }

    private McpDiagnosticResult check(String target) throws Exception {
        String responses = """
                {"type":"control_response","response":{"request_id":"init","subtype":"success"}}
                {"type":"control_response","response":{"request_id":"status-0","subtype":"success","response":{"mcpServers":[{"name":"target","status":"pending"}]}}}
                {"type":"control_response","response":{"request_id":"status-1","subtype":"success","response":{"mcpServers":[{"name":"other","status":"connected","tools":[{},{}]},%s]}}}
                """.formatted(target.strip());
        var sent = new ByteArrayOutputStream();
        try (var request = request("claude-agent-acp")) {
            var result = new ClaudeMcpDiagnostics(json).checkSession(request, new StringReader(responses), sent);
            try (var frames = json.readerFor(JsonNode.class).<JsonNode>readValues(sent.toByteArray())) {
                assertEquals(List.of("initialize", "mcp_status", "mcp_status"), frames.readAll().stream()
                        .map(frame -> frame.at("/request/subtype").asText()).toList());
            }
            return result;
        }
    }

    @Test
    void pollsNamedServerAndCountsItsTools() throws Exception {
        assertEquals(1, check("""
                {"name":"target","status":"connected","tools":[{"name":"echo"}]}
                """).toolCount());
    }

    @Test
    void connectedWithoutInventoryHasUnknownCount() throws Exception {
        var result = check("""
                {"name":"target","status":"connected"}
                """);
        assertTrue(result.success());
        assertNull(result.toolCount());
    }

    @Test
    void emptyInventoryCanAlsoMeanDiscoveryFailed() throws Exception {
        var result = check("""
                {"name":"target","status":"connected","tools":[]}
                """);
        assertTrue(result.success());
        assertNull(result.toolCount());
    }

    @Test
    void nativeClaudeWithoutAcpBridgeIsUnsupported() throws Exception {
        try (var request = request("claude")) {
            var result = new ClaudeMcpDiagnostics(json).diagnose(request);
            assertEquals("UNSUPPORTED", result.stage());
            assertTrue(result.error().contains("claude-agent-acp"));
        }
    }

    @Test
    void agentReportedFailureIsPreserved() throws Exception {
        var result = check("""
                {"name":"target","status":"failed","error":"fixture failure"}
                """);
        assertFalse(result.success());
        assertEquals("AGENT_STATUS", result.stage());
        assertTrue(result.error().contains("fixture failure"));
    }

    @Test
    void reportsWhenInstalledBridgeStaysInAcpMode() throws Exception {
        try (var request = request("claude-agent-acp")) {
            var response = new StringReader("""
                    {"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"invalid request"}}
                    """);
            var result = new ClaudeMcpDiagnostics(json).checkSession(request, response, OutputStream.nullOutputStream());
            assertEquals("UNSUPPORTED", result.stage());
        }
    }
}
