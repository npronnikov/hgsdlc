package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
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

    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    @BeforeEach
    void prepare() throws Exception {
        when(request.agent()).thenReturn("codex");
        when(request.serverName()).thenReturn("target");
        when(request.workspace()).thenReturn(temp);
        var config = json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"/bin/echo","args":["a b",""]},
                 "environment":[{"name":"TOKEN","value":{"kind":"SECRET"}}]}
                """);
        when(request.setting()).thenReturn(new McpRunSnapshot.Setting(McpTransport.STDIO, config, List.of()));
        when(request.resolvedSecrets()).thenReturn(Map.of("env:TOKEN", "test-token"));
        when(request.remaining()).thenReturn(Duration.ofSeconds(2));
    }

    private McpDiagnosticResult check(String... replies) throws Exception {
        return runAgent(request, replies);
    }

    // Reply only after the client sends the corresponding request, like a real async ACP agent.
    static McpDiagnosticResult runAgent(AgentMcpProbe.Request request, String... replies) throws Exception {
        Path cwd = request.workspace();
        var script = new StringBuilder("set -e\n");
        for (String reply : replies) {
            script.append("IFS= read -r frame\nprintf '%s\\n' \"$frame\" >> requests\ncat <<'EOF'\n")
                    .append(reply.stripTrailing()).append("\nEOF\n");
        }
        Files.writeString(cwd.resolve("peer.sh"), script);
        var process = new ProcessBuilder("bash", "peer.sh").directory(cwd.toFile()).start();
        try (var connection = AcpClientSideConnection.forDiagnostics(process, cwd, new ObjectMapper())) {
            when(request.start(anyMap())).thenReturn(new AcpProcessLauncher.StartedAcpProcess("peer", process, connection));
            return new AgentMcpProbe().diagnose(request);
        }
    }

    private String requests() throws Exception {
        return Files.readString(temp.resolve("requests"));
    }

    private String chunk(String text) throws Exception {
        return json.writeValueAsString(Map.of("method", "session/update", "params", Map.of(
                "sessionId", "ours", "update", Map.of("sessionUpdate", "agent_message_chunk",
                        "content", Map.of("type", "text", "text", text))))) + "\n";
    }

    @Test
    void usesOnlyAdvertisedLocalCommandAndReadsChunksForThisSession() throws Exception {
        var result = check("banner\n" + INIT, SESSION + COMMANDS,
                chunk(OK.substring(0, 29)) + chunk(OK.substring(29)) + END);
        assertTrue(result.success());
        verify(request).start(Map.of());
        var frames = requests().lines().toList();
        assertEquals(3, frames.size());
        for (String line : frames) assertEquals("2.0", json.readTree(line).path("jsonrpc").asText());
        assertEquals("initialize", json.readTree(frames.getFirst()).path("method").asText());
        assertFalse(json.readTree(frames.getFirst()).at("/params/clientCapabilities").has("fs"));
        var session = json.readTree(frames.get(1));
        assertEquals("session/new", session.path("method").asText());
        assertEquals(temp.toString(), session.at("/params/cwd").asText());
        assertEquals(json.readTree("""
                [{"name":"target","command":"/bin/echo","args":["a b",""],"env":[{"name":"TOKEN","value":"test-token"}]}]
                """), session.at("/params/mcpServers"));
        var prompt = json.readTree(frames.getLast());
        assertEquals("session/prompt", prompt.path("method").asText());
        assertEquals("ours", prompt.at("/params/sessionId").asText());
        assertEquals("/mcp", prompt.at("/params/prompt/0/text").asText());
    }

    @Test
    void refusesFileAndPermissionRequestsDuringLocalCommand() throws Exception {
        var result = check(INIT, SESSION + COMMANDS, """
                {"id":41,"method":"fs/write_text_file","params":{"sessionId":"ours","path":"file","content":"data"}}
                """, """
                {"id":42,"method":"session/request_permission","params":{"sessionId":"ours","options":[]}}
                """, chunk(OK) + END);
        assertTrue(result.success());
        var frames = requests().lines().toList();
        assertEquals(5, frames.size());
        for (int i = 3; i < 5; i++) assertEquals(-32601, json.readTree(frames.get(i)).at("/error/code").asInt());
        assertFalse(Files.exists(temp.resolve("file")));
    }

    @Test
    void acceptsEarlyCommandListAndMatchesTheNamedServerInMixedResults() throws Exception {
        var status = "**MCP servers:** 2 (1 failed, 1 connected)\n\n**Failed**\n- `other`: failed\n\n**Connected**\n- `target`: 1 tool";
        assertTrue(check(INIT, COMMANDS + SESSION, chunk(status) + END).success());
    }

    @Test
    void neverPromptsIfAgentWithdrawsTheCommandBeforeSessionCreationCompletes() throws Exception {
        var result = check(INIT, COMMANDS + COMMANDS.replace("mcp", "mcp-other") + SESSION);
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertFalse(requests().contains("session/prompt"));
    }

    @Test
    void neverPromptsWithoutTheCommandInTheCurrentSession() throws Exception {
        var result = check(INIT, SESSION + COMMANDS.replace("ours", "foreign") + COMMANDS.replace("mcp", "mcp-other"));
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertEquals(2, requests().lines().count());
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
        var result = check(INIT, SESSION + chunk(OK) + COMMANDS, chunk(OK).replace("ours", "foreign")
                + chunk(OK).replace("agent_message_chunk", "agent_thought_chunk") + chunk(status) + END);
        assertFalse(result.success());
        assertEquals("AGENT_STATUS", result.stage());
        assertNull(result.error());
    }

    @Test
    void rejectsAnotherBridgeBeforeCreatingSession() throws Exception {
        assertEquals("UNSUPPORTED_VERSION", check(INIT.replace("codex-acp", "other")).errorCode());
        assertEquals(1, requests().lines().count());
    }

    @Test
    void doesNotSendHttpCredentialsToABridgeWithoutHttpSupport() throws Exception {
        when(request.agent()).thenReturn("claude");
        var init = INIT.replace("codex-acp", "claude-agent-acp");
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://example.test/mcp"}}
                """);
        when(request.setting()).thenReturn(new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()));
        var result = check(init);
        assertEquals("UNSUPPORTED_VERSION", result.errorCode());
        assertEquals(1, requests().lines().count());
    }

    @Test
    void gigaCodeConfirmsOnlyToolsDiscoveredInTheCurrentSession() throws Exception {
        when(request.agent()).thenReturn("gigacode");
        var result = check(INIT.replace("@agentclientprotocol/codex-acp", "gigacode"), SESSION, """
                {"id":3,"result":{"sessionId":"ours","usage":{"mcpTools":[]}}}
                """, """
                {"id":4,"result":{"sessionId":"ours","usage":{"mcpTools":[{"name":"target__get_ticket"}]}}}
                """);
        assertTrue(result.success());
        var frames = requests().lines().toList();
        assertEquals(4, frames.size());
        var status = json.readTree(frames.getLast());
        assertEquals("qwen/status/session/context_usage", status.path("method").asText());
        assertTrue(status.at("/params/detail").asBoolean());
        assertEquals("ours", status.at("/params/sessionId").asText());
    }

    @Test
    void gigaCodeDoesNotTreatSimilarNamesOrEmptyInventoriesAsConfirmation() throws Exception {
        when(request.agent()).thenReturn("gigacode");
        when(request.remaining()).thenReturn(Duration.ofMillis(300));
        var result = check(INIT.replace("@agentclientprotocol/codex-acp", "gigacode"), SESSION, """
                {"id":3,"result":{"sessionId":"ours","usage":{"mcpTools":[{"name":"target2__ok"},{"name":"target__"}]}}}
                """);
        assertEquals("NO_VISIBLE_TOOLS", result.errorCode());
    }

    @Test
    void requiresCompletedTurn() throws Exception {
        assertFalse(check(INIT, SESSION + COMMANDS, chunk(OK) + END.replace("end_turn", "cancelled")).success());
    }

    @Test
    void distinguishesAgentLoginFromServerAuthenticationWithoutLeakingErrors() throws Exception {
        var result = check(INIT, """
                {"id":2,"error":{"code":-32000,"message":"fixture-secret"}}
                """);
        assertEquals("AGENT_AUTH_REQUIRED", result.errorCode());
        assertFalse(json.writeValueAsString(result).contains("fixture-secret"));
        assertFalse(requests().contains("/mcp"));
    }

    @Test
    void reportsServerAuthentication() throws Exception {
        var result = check(INIT, SESSION + COMMANDS,
                chunk("**MCP servers:** 1 (1 needs authentication)\n\n**Needs authentication**\n- `target`: not signed in") + END);
        assertEquals("AUTH_REQUIRED", result.errorCode());
    }

    @Test
    void oversizedAgentFrameIsRejected() throws Exception {
        var result = check("x".repeat(4 * 1024 * 1024 + 1) + "\n" + INIT, SESSION + COMMANDS, chunk(OK) + END);
        assertFalse(result.success());
        assertFalse(requests().contains("session/new"));
    }
}
