package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AcpMcpSessionTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode session(String agent, McpTransport transport, JsonNode config, Map<String, String> secrets) throws Exception {
        Path bridge = Files.writeString(temp.resolve("test-agent"), """
                #!/bin/sh
                set -eu
                agent="%s"
                if [ "$agent" = qwen ] || [ "$agent" = gigacode ]; then
                    [ "$1" = "--allowed-mcp-server-names=target" ]
                    shift
                fi
                if [ "$agent" = gigacode ]; then
                    [ "$1" = "--exclude-tools=tool_search" ]
                    shift
                fi
                [ "$#" = 0 ]
                [ ! -e .codex-home/config.toml ]
                [ ! -e .qwen/settings.json ]
                [ ! -e .gigacode/settings.json ]
                if [ "$agent" = claude ]; then
                    for dir in "$CLAUDE_CONFIG_DIR" "$CLAUDE_SECURESTORAGE_CONFIG_DIR" "$XDG_CACHE_HOME"; do
                        case "$dir" in "$PWD"/*) ;; *) exit 1 ;; esac
                        [ ! -e "$dir/.credentials.json" ]
                    done
                fi
                [ ! -e .hgsdlc/mcp/claude-mcp.json ]
                [ -z "${REVIEW_TOKEN+x}${HGSDLC_ENV_CANARY+x}" ]
                case "$*" in *test-token*) exit 12 ;; esac
                read -r frame
                echo '{"id":1,"result":{"agentInfo":{"name":"%s"},"protocolVersion":1,"agentCapabilities":{"mcpCapabilities":{"http":true}}}}'
                read -r frame
                printf '%%s\\n' "$frame" > "$(dirname "$0")/session"
                echo '{"id":2,"result":{"sessionId":"s"}}'
                if [ "$agent" = gigacode ]; then
                    read -r frame
                    echo '{"id":3,"result":{"sessionId":"s","usage":{"mcpTools":[{"name":"target__foo"}]}}}'
                    exit 0
                fi
                if [ "$agent" = qwen ]; then
                    read -r frame
                    echo '{"id":3,"result":{"sessionId":"s","mcp":{"initialized":true,"discoveryState":"completed","servers":[{"name":"target","configOrigin":"runtime","mcpStatus":"connected"}]}}}'
                    exit 0
                fi
                echo '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"available_commands_update","availableCommands":[{"name":"mcp"}]}}}'
                read -r frame
                printf '%%s\\n' '{"method":"session/update","params":{"sessionId":"s","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"**MCP servers:** 1 (1 connected)\\n\\n**Connected**\\n- `target`: 0 tools"}}}}'
                echo '{"id":3,"result":{"stopReason":"end_turn"}}'
                """.formatted(agent, switch (agent) {
                    case "qwen" -> "qwen-code";
                    case "gigacode" -> "gigacode";
                    case "codex" -> "@agentclientprotocol/codex-acp";
                    default -> "@agentclientprotocol/claude-agent-acp";
                }));
        assertTrue(bridge.toFile().setExecutable(true));
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.getRuntimeCodingAgent()).thenReturn(agent);
        when(settings.getRuntimeAgentLaunchCommand(agent)).thenReturn(bridge.toString());
        var adapter = new AgentMcpDiagnosticsAdapter(settings, () -> temp.toString(),
                new AcpProcessLauncher(null, json), new AgentMcpProbe());
        var result = adapter.diagnose("target", new McpRunSnapshot.Setting(transport, config, List.of()),
                secrets, Duration.ofSeconds(5));
        assertTrue(result.success());
        var frame = json.readTree(Files.readString(temp.resolve("session")));
        assertEquals("session/new", frame.path("method").asText());
        Path cwd = Path.of(frame.at("/params/cwd").asText());
        if (config.at("/connection/cwd").isTextual()) {
            assertEquals(cwd.resolve("main").toString(), frame.at("/params/mcpServers/0/args/1").asText());
        }
        assertFalse(Files.exists(cwd));
        assertEquals(1, frame.at("/params/mcpServers").size());
        return frame.at("/params/mcpServers/0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude", "codex", "qwen", "gigacode"})
    void passesStdioArgumentsAndBothKindsOfEnvironmentValuesOnlyToTheSession(String agent) throws Exception {
        var config = json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"echo","args":["a b",""],"cwd":"${PROJECT_ROOT}"},
                 "environment":[{"name":"REVIEW_TOKEN","value":{"kind":"SECRET"}},
                                {"name":"LABEL","value":{"kind":"PLAIN","value":"hello"}}]}
                """);
        var server = session(agent, McpTransport.STDIO, config, Map.of("env:REVIEW_TOKEN", "test-token"));
        assertEquals("/usr/bin/env", server.path("command").asText());
        var args = server.path("args");
        assertEquals("-C", args.get(0).asText());
        assertEquals("--", args.get(2).asText());
        assertTrue(Path.of(args.get(3).asText()).isAbsolute());
        assertEquals("echo", Path.of(args.get(3).asText()).getFileName().toString());
        assertEquals("a b", args.get(4).asText());
        assertEquals("", args.get(5).asText());
        assertFalse(server.path("command").asText().contains("test-token"));
        assertFalse(args.toString().contains("test-token"));
        assertTrue(json.readTree("""
                [{"name":"REVIEW_TOKEN","value":"test-token"},{"name":"LABEL","value":"hello"}]
                """).equals(server.path("env")));
    }

    @Test
    void refusesToCheckAPartialConfigurationWhenAnOptionCannotBeSentViaAcp() throws Exception {
        var request = mock(AgentMcpProbe.Request.class);
        var config = json.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"example","disabled":true}}
                """);
        when(request.setting()).thenReturn(new McpRunSnapshot.Setting(McpTransport.STDIO, config, List.of()));
        var result = new AgentMcpProbe().diagnose(request);
        assertEquals("UNSUPPORTED_OPTIONS", result.errorCode());
        verify(request, never()).start(anyMap());
    }

    @ParameterizedTest
    @ValueSource(strings = {"claude", "codex", "qwen", "gigacode"})
    void passesTypedHttpWithBearerAndPlainAndSavedSecretHeaders(String agent) throws Exception {
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://example.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET"}}},
                 "headers":[{"name":"X-Secret","value":{"kind":"SECRET","secret_id":"fe902d5e-033d-4476-aaa9-378bee66ea0b"}},
                            {"name":"X-Label","value":{"kind":"PLAIN","value":"literal"}}]}
                """);
        var server = session(agent, McpTransport.HTTP, config, Map.of(
                "auth:bearer", "test-token",
                "header:X-Secret", "saved"));
        assertEquals(json.readTree("""
                {"type":"http","name":"target","url":"https://example.test/mcp",
                 "headers":[{"name":"Authorization","value":"Bearer test-token"},
                            {"name":"X-Secret","value":"saved"},{"name":"X-Label","value":"literal"}]}
                """), server);
        assertFalse(config.toString().contains("test-token"));
    }
}
