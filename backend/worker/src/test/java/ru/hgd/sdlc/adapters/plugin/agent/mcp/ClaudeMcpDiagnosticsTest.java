package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClaudeMcpDiagnosticsTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode session(McpTransport transport, JsonNode config, Map<String, String> secrets) throws Exception {
        Path operator = Files.createDirectory(temp.resolve("operator"));
        Files.writeString(operator.resolve(".credentials.json"), "unrelated");
        Path bridge = Files.writeString(temp.resolve("claude-agent-acp"), """
                #!/bin/sh
                set -eu
                [ "$#" = 0 ]
                for dir in "$CLAUDE_CONFIG_DIR" "$CLAUDE_SECURESTORAGE_CONFIG_DIR" "$XDG_CACHE_HOME"; do
                    case "$dir" in "$PWD"/*) ;; *) exit 1 ;; esac
                    [ ! -e "$dir/.credentials.json" ]
                done
                [ ! -e .hgsdlc/mcp/claude-mcp.json ]
                [ -z "${REVIEW_TOKEN:-}" ]
                read -r frame
                echo '{"id":1,"result":{"agentInfo":{"name":"@agentclientprotocol/claude-agent-acp"},"protocolVersion":1,"agentCapabilities":{"mcpCapabilities":{"http":true}}}}'
                read -r frame
                printf '%s\\n' "$frame" > "$(dirname "$0")/session"
                echo '{"id":2,"result":{"sessionId":"s"}}'
                echo '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"mcp"}]}}}'
                read -r frame
                printf '%s\\n' '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"**MCP servers:** 1 (1 connected)\\n\\n**Connected**\\n- `target`: 0 tools"}}}}'
                echo '{"id":3,"result":{"stopReason":"end_turn"}}'
                """);
        assertTrue(bridge.toFile().setExecutable(true));
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn("claude");
        when(settings.getRuntimeAgentLaunchCommand("claude")).thenReturn(bridge.toString());
        var adapter = new AgentMcpDiagnosticsAdapter(settings, () -> temp.toString(),
                new McpWorkspaceMaterializer(json, List.of(new ClaudeMcpConfigRenderer())),
                mock(RunWorkspaceBootstrap.class), new AcpProcessLauncher(null, json), List.of(new ClaudeMcpDiagnostics(json)));
        var result = adapter.diagnose("target", new McpRunSnapshot.Setting(transport, config, List.of()),
                secrets, true, false, Duration.ofSeconds(5));
        assertTrue(result.success(), result.toString());
        var frame = json.readTree(Files.readString(temp.resolve("session")));
        assertEquals("session/new", frame.path("method").asText());
        Path cwd = Path.of(frame.at("/params/cwd").asText());
        if (config.at("/connection/cwd").isTextual()) assertEquals("main", cwd.getFileName().toString());
        assertFalse(Files.exists(cwd));
        assertEquals(1, frame.at("/params/mcpServers").size());
        assertEquals("unrelated", Files.readString(operator.resolve(".credentials.json")));
        return frame.at("/params/mcpServers/0");
    }

    @Test
    void passesStdioArgumentsAndBothKindsOfEnvironmentValuesOnlyToTheSession() throws Exception {
        var config = json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"example","args":["a b",""],"cwd":"${PROJECT_ROOT}"},
                 "environment":[{"name":"REVIEW_TOKEN","value":{"kind":"SECRET"}},
                                {"name":"LABEL","value":{"kind":"PLAIN","value":"hello"}}]}
                """);
        var server = session(McpTransport.STDIO, config, Map.of("REVIEW_TOKEN", "test-token"));
        assertEquals(json.readTree("""
                {"name":"target","command":"example","args":["a b",""],
                 "env":[{"name":"REVIEW_TOKEN","value":"test-token"},{"name":"LABEL","value":"hello"}]}
                """), server);
    }

    @Test
    void refusesToCheckAPartialConfigurationWhenAClaudeOptionCannotBeSentViaAcp() throws Exception {
        var request = mock(AgentMcpProbe.Request.class);
        var config = json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"example","disabled":true}}
                """);
        when(request.setting()).thenReturn(new McpRunSnapshot.Setting(McpTransport.STDIO, config, List.of()));
        var result = new ClaudeMcpDiagnostics(json).diagnose(request);
        assertEquals("UNSUPPORTED_CLAUDE_OPTIONS", result.errorCode());
        verify(request, never()).start(anyList(), anyMap());
    }

    @Test
    void passesTypedHttpWithBearerAndPlainAndSavedSecretHeaders() throws Exception {
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://example.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET"}}},
                 "headers":[{"name":"X-Secret","value":{"kind":"SECRET","secret_id":"fe902d5e-033d-4476-aaa9-378bee66ea0b"}},
                            {"name":"X-Label","value":{"kind":"PLAIN","value":"literal"}}]}
                """);
        var server = session(McpTransport.HTTP, config, Map.of(
                McpEnvironmentNameUtil.bearerTokenName(config.at("/connection/auth/token"), "target"), "test-token",
                McpEnvironmentNameUtil.headerSecretName(config.at("/headers/0/value"), "target", "X-Secret"), "saved"));
        assertEquals(json.readTree("""
                {"type":"http","name":"target","url":"https://example.test/mcp",
                 "headers":[{"name":"Authorization","value":"Bearer test-token"},
                            {"name":"X-Secret","value":"saved"},{"name":"X-Label","value":"literal"}]}
                """), server);
        assertFalse(config.toString().contains("test-token"));
    }
}
