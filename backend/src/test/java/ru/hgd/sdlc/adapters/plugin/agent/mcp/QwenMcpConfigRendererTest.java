package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class QwenMcpConfigRendererTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final QwenMcpConfigRenderer renderer = new QwenMcpConfigRenderer();

    @Test
    void qwenSettingsRenderHttpServerWithoutCommand() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "qwen",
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

        String json = rendered.filesToWrite().get(Path.of(".qwen/settings.json"));
        Assertions.assertTrue(json.contains("\"httpUrl\":\"https://mcp.example.com\""));
        Assertions.assertTrue(json.contains(
                "\"Authorization\":\"Bearer ${MCP_SECRET_00000000000000000000000000000001}\""
        ));
        Assertions.assertTrue(json.contains("\"X-Mode\":\"readonly\""));
        Assertions.assertTrue(json.contains(
                "\"X-Api-Key\":\"${MCP_SECRET_00000000000000000000000000000002}\""
        ));
        Assertions.assertFalse(json.contains("\"command\":\"\""));
    }

    @Test
    void qwenSettingsRenderStreamableHttpAsHttpUrl() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "qwen",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("docs", new McpRunSnapshot.Setting(
                        McpTransport.STREAMABLE_HTTP,
                        objectMapper.readTree("""
                                {
                                  "server_name": "docs",
                                  "connection": {
                                    "type": "STREAMABLE_HTTP",
                                    "url": "https://mcp.example.com/mcp",
                                    "auth": { "type": "NONE" }
                                  }
                                }
                                """),
                        List.of()
                )),
                List.of("docs")
        ));

        String json = rendered.filesToWrite().get(Path.of(".qwen/settings.json"));
        Assertions.assertTrue(json.contains("\"httpUrl\":\"https://mcp.example.com/mcp\""));
        Assertions.assertFalse(json.contains("\"command\""));
    }
}
