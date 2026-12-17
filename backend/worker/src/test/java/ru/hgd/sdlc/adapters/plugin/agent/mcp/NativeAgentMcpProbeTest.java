package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeAgentMcpProbeTest {
    private static final String INIT = """
            {"id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"@agentclientprotocol/codex-acp"}}}
            """;
    private static final String SESSION = """
            {"id":2,"result":{"sessionId":"ours"}}
            """;
    private static final String COMMANDS = """
            {"method":"session/update","params":{"sessionId":"ours","update":{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"mcp"}]}}}
            """;
    private static final String END = """
            {"id":3,"result":{"stopReason":"end_turn"}}
            """;
    private static final String OK = "**MCP servers:** 1 (1 connected)\n\n**Connected**\n- `target`: 0 tools";

    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    private final Process process = mock(Process.class);
    private final ByteArrayOutputStream requests = new ByteArrayOutputStream();

    @BeforeEach
    void prepare() throws Exception {
        when(request.agent()).thenReturn("codex");
        when(request.serverName()).thenReturn("target");
        when(request.workspace()).thenReturn(Path.of("/workspace"));
        when(request.remaining()).thenReturn(Duration.ofSeconds(2));
        when(request.start(anyList(), anyMap())).thenReturn(process);
        when(process.getOutputStream()).thenReturn(requests);
    }

    private McpDiagnosticResult check(String frames) throws Exception {
        when(process.getInputStream()).thenReturn(new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8)));
        return new CodexMcpDiagnostics(json).diagnose(request);
    }

    private String chunk(String text) throws Exception {
        return json.writeValueAsString(Map.of("method", "session/update", "params", Map.of(
                "sessionId", "ours", "update", Map.of("sessionUpdate", "agent_message_chunk",
                        "content", Map.of("type", "text", "text", text))))) + "\n";
    }

    @Test
    void usesOnlyAdvertisedLocalCommandAndReadsChunksForThisSession() throws Exception {
        var result = check("banner\n" + INIT + SESSION + COMMANDS
                + chunk(OK.substring(0, 29)) + chunk(OK.substring(29)) + END);
        assertTrue(result.success());
        verify(request).start(List.of(), Map.of());
        var frames = requests.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(3, frames.size());
        for (String line : frames) assertEquals("2.0", json.readTree(line).path("jsonrpc").asText());
        assertEquals("initialize", json.readTree(frames.getFirst()).path("method").asText());
        var session = json.readTree(frames.get(1));
        assertEquals("session/new", session.path("method").asText());
        assertEquals("/workspace", session.at("/params/cwd").asText());
        assertEquals(json.createArrayNode(), session.at("/params/mcpServers"));
        var prompt = json.readTree(frames.getLast());
        assertEquals("session/prompt", prompt.path("method").asText());
        assertEquals("ours", prompt.at("/params/sessionId").asText());
        assertEquals("/mcp", prompt.at("/params/prompt/0/text").asText());
    }

    @Test
    void acceptsEarlyCommandListAndMatchesTheNamedServerInMixedResults() throws Exception {
        var status = "**MCP servers:** 2 (1 failed, 1 connected)\n\n**Failed**\n- `other`: failed\n\n**Connected**\n- `target`: 1 tool";
        assertTrue(check(INIT + COMMANDS + SESSION + chunk(status) + END).success());
    }

    @Test
    void neverPromptsWithoutTheCommandInTheCurrentSession() throws Exception {
        var result = check(INIT + SESSION + COMMANDS.replace("ours", "foreign") + COMMANDS.replace("mcp", "mcp-other"));
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertEquals(2, requests.toString(StandardCharsets.UTF_8).lines().count());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "**MCP servers:** 2 (1 connected, 1 failed)\n\n**Failed**\n- `target`: 1 tool\n\n**Connected**\n- `target2`: 1 tool",
            "**MCP servers:** 1 (1 failed)\n\n**Failed**\n- `target`: 1 tool",
            "**MCP servers:** 1 (1 connected)\n\n**Connected**\n- `target-extra`: 2 tools",
            "**MCP servers:** 1 (1 connected)\n\n**Unknown**\n- `target`: connected",
            OK + "\n\n**Failed**\n- `target`: unavailable",
            "**MCP servers:** 1 (1 failed)\n\n**Connected**\n- `target`: 1 tool",
            "**MCP servers:** 1 (1 connected)\n\n**Connected**\n- `other`: 1 tool\n\nNotes\n- `target`: 1 tool",
            "**MCP servers:** 1 (1 connected)\n\n**Connected**\n- `target`: connection failed",
            "The target is connected.", "No MCP servers are configured."
    })
    void rejectsUnconfirmedStatusAndIgnoresUnrelatedOutput(String status) throws Exception {
        var result = check(INIT + SESSION + chunk(OK) + COMMANDS + chunk(OK).replace("ours", "foreign")
                + chunk(OK).replace("agent_message_chunk", "agent_thought_chunk") + chunk(status) + END);
        assertFalse(result.success());
        assertEquals("AGENT_STATUS", result.stage());
        assertNull(result.error());
    }

    @Test
    void rejectsAnotherBridgeBeforeCreatingSession() throws Exception {
        assertEquals("UNSUPPORTED_VERSION", check(INIT.replace("codex-acp", "other")).errorCode());
        assertEquals(1, requests.toString(StandardCharsets.UTF_8).lines().count());
    }

    @Test
    void doesNotSendHttpCredentialsToABridgeWithoutHttpSupport() throws Exception {
        when(request.agent()).thenReturn("claude");
        var init = INIT.replace("codex-acp", "claude-agent-acp");
        when(process.getInputStream()).thenReturn(new ByteArrayInputStream(init.getBytes(StandardCharsets.UTF_8)));
        var result = AcpMcpSession.check(json, request, request.workspace(), List.of(Map.of("type", "http")), Map.of());
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertEquals(1, requests.toString(StandardCharsets.UTF_8).lines().count());
    }

    @Test
    void requiresCompletedTurn() throws Exception {
        assertFalse(check(INIT + SESSION + COMMANDS + chunk(OK) + END.replace("end_turn", "cancelled")).success());
    }

    @Test
    void distinguishesAgentLoginFromServerAuthenticationWithoutLeakingErrors() throws Exception {
        var result = check(INIT + """
                {"id":2,"error":{"code":-32000,"message":"fixture-secret"}}
                """);
        assertEquals("AGENT_AUTH_REQUIRED", result.errorCode());
        assertFalse(json.writeValueAsString(result).contains("fixture-secret"));
        assertFalse(requests.toString(StandardCharsets.UTF_8).contains("/mcp"));
    }

    @Test
    void reportsServerAuthentication() throws Exception {
        var result = check(INIT + SESSION + COMMANDS
                + chunk("**MCP servers:** 1 (1 needs authentication)\n\n**Needs authentication**\n- `target`: not signed in") + END);
        assertEquals("AUTH_REQUIRED", result.errorCode());
    }

    @Test
    void oversizedAgentFrameIsRejected() {
        assertThrows(IOException.class, () -> check("x".repeat(4 * 1024 * 1024 + 1) + "\n" + INIT + SESSION + COMMANDS + END));
    }
}
