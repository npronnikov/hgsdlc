package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class CodexMcpConfigRendererTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CodexMcpConfigRenderer renderer = new CodexMcpConfigRenderer();

    @Test
    void codexTomlContainsOnlySelectedServers() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of(
                        "github", setting("npx"),
                        "docs", setting("docs-mcp")
                ),
                List.of("github")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("[mcp_servers.github]"));
        Assertions.assertTrue(toml.contains("command = \"npx\""));
        Assertions.assertFalse(toml.contains("docs"));
        Assertions.assertTrue(rendered.additionalCliArgs().isEmpty());
    }

    @Test
    void codexTomlResolvesProjectRootPlaceholderInCwd() throws Exception {
        Path projectRoot = Path.of("/tmp/project");
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                projectRoot,
                Path.of("/tmp/run"),
                Map.of("github", setting("npx", "${PROJECT_ROOT}/tools")),
                List.of("github")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        String expectedCwd = projectRoot.toAbsolutePath().normalize().toString().replace('\\', '/') + "/tools";
        Assertions.assertTrue(toml.contains("cwd = \"" + expectedCwd + "\""));
        Assertions.assertFalse(toml.contains("${PROJECT_ROOT}"));
    }

    @Test
    void codexTomlIncludesStdioEnvironment(@TempDir Path root) throws Exception {
        var request = new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("github", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("""
                                {
                                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                                  "environment": [
                                    { "name": "GITHUB_TOKEN", "value": { "kind": "SECRET", "secret_id": "00000000-0000-0000-0000-000000000001" } },
                                    { "name": "MODE", "value": { "kind": "PLAIN", "value": "readonly" } }
                                  ]
                                }
                                """),
                        List.of("GITHUB_TOKEN")
                )),
                List.of("github")
        );
        var rendered = renderer.render(request);

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("[mcp_servers.github.env]"));
        Assertions.assertTrue(toml.contains("env_vars = [\"GITHUB_TOKEN\"]"));
        Assertions.assertFalse(toml.contains("\"GITHUB_TOKEN\" ="));
        Assertions.assertTrue(toml.contains("\"MODE\" = \"readonly\""));
        var files = new McpWorkspaceMaterializer(objectMapper, List.of(renderer));
        var diagnostic = new McpDiagnosticWorkspace(objectMapper, files, List.of(renderer))
                .materialize("codex", root, "github", request.settings().get("github"));
        Assertions.assertEquals(rendered.filesToWrite(), diagnostic.filesToWrite());
    }

    @Test
    void codexTomlIncludesCustomConnectionFields() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("github", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("""
                                {
                                  "connection": {
                                    "type": "LOCAL_COMMAND",
                                    "command": "npx",
                                    "timeout-ms": 30000,
                                    "disabled": false
                                  }
                                }
                                """),
                        List.of()
                )),
                List.of("github")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("\"timeout-ms\" = 30000"));
        Assertions.assertTrue(toml.contains("\"disabled\" = false"));
    }

    @Test
    void codexTomlRendersHttpServerWithoutCommand() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("docs", new McpRunSnapshot.Setting(
                        McpTransport.HTTP,
                        objectMapper.readTree("""
                                {
                                  "server_name": "docs",
                                  "connection": {
                                    "type": "REMOTE_ENDPOINT",
                                    "url": "https://mcp.example.com",
                                    "auth": {
                                      "type": "BEARER",
                                      "token": { "kind": "SECRET", "secret_id": "00000000-0000-0000-0000-000000000001" }
                                    }
                                  },
                                  "headers": [
                                    { "name": "X-Mode", "value": { "kind": "PLAIN", "value": "readonly" } },
                                    { "name": "X-Api-Key", "value": { "kind": "SECRET", "secret_id": "00000000-0000-0000-0000-000000000002" } }
                                  ]
                                }
                                """),
                        List.of(
                                "MCP_SECRET_00000000000000000000000000000001",
                                "MCP_SECRET_00000000000000000000000000000002"
                        )
                )),
                List.of("docs")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("[mcp_servers.docs]"));
        Assertions.assertTrue(toml.contains("url = \"https://mcp.example.com\""));
        Assertions.assertTrue(toml.contains(
                "bearer_token_env_var = \"MCP_SECRET_00000000000000000000000000000001\""
        ));
        Assertions.assertTrue(toml.contains("http_headers = { \"X-Mode\" = \"readonly\" }"));
        Assertions.assertTrue(toml.contains(
                "env_http_headers = { \"X-Api-Key\" = \"MCP_SECRET_00000000000000000000000000000002\" }"
        ));
        Assertions.assertFalse(toml.contains("command = \"\""));
    }

    @Test
    void diagnosticEscapesControlCharactersInPlainHttpHeaders(@TempDir Path root) throws Exception {
        var config = objectMapper.createObjectNode();
        config.putObject("connection").put("url", "https://example.test/mcp");
        var entry = config.putArray("headers").addObject();
        entry.put("name", "X-Test");
        entry.putObject("value").put("kind", "PLAIN").put("value", "line1\r\nline2\t\"\\\u007f");
        var files = new McpWorkspaceMaterializer(objectMapper, List.of(renderer));
        var result = new McpDiagnosticWorkspace(objectMapper, files, List.of(renderer)).materialize("codex", root,
                "target", new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()));
        var toml = result.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("line1\\r\\nline2\\t\\\"\\\\\\u007F"));
    }

    private McpRunSnapshot.Setting setting(String command) throws Exception {
        return setting(command, null);
    }

    private McpRunSnapshot.Setting setting(String command, String cwd) throws Exception {
        String cwdJson = cwd == null ? "" : ",\"cwd\":\"" + cwd + "\"";
        return new McpRunSnapshot.Setting(
                McpTransport.STDIO,
                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"" + command + "\",\"args\":[\"-y\"]" + cwdJson + "}}"),
                List.of("TOKEN")
        );
    }
}
