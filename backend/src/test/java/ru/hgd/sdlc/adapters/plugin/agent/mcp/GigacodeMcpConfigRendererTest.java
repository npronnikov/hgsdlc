package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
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

class GigacodeMcpConfigRendererTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final GigacodeMcpConfigRenderer renderer = new GigacodeMcpConfigRenderer();

    @Test
    void gigacodeSettingsContainsExactAllowlist() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "gigacode",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of("github", setting()),
                List.of("github")
        ));

        JsonNode root = objectMapper.readTree(rendered.filesToWrite().get(Path.of(".gigacode/settings.json")));
        Assertions.assertEquals("github", root.path("mcp").path("allowed").get(0).asText());
        Assertions.assertTrue(root.path("mcpServers").has("github"));
    }

    @Test
    void gigacodeSettingsIncludesCustomConnectionFields() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "gigacode",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of("github", new McpRunSnapshot.Setting(
                        McpTransport.STDIO,
                        objectMapper.readTree("""
                                {
                                  "connection": {
                                    "type": "LOCAL_COMMAND",
                                    "command": "npx",
                                    "timeout": "30"
                                  }
                                }
                                """),
                        List.of()
                )),
                List.of("github")
        ));

        JsonNode root = objectMapper.readTree(rendered.filesToWrite().get(Path.of(".gigacode/settings.json")));
        Assertions.assertEquals("30", root.path("mcpServers").path("github").path("timeout").asText());
    }

    @Test
    void gigacodeSettingsRenderStreamableHttpAsHttpUrl() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "gigacode",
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

        JsonNode root = objectMapper.readTree(rendered.filesToWrite().get(Path.of(".gigacode/settings.json")));
        Assertions.assertEquals("https://mcp.example.com/mcp",
                root.path("mcpServers").path("docs").path("httpUrl").asText());
        Assertions.assertTrue(root.path("mcp").path("allowed").toString().contains("docs"));
    }

    private McpRunSnapshot.Setting setting() throws Exception {
        return new McpRunSnapshot.Setting(
                McpTransport.STDIO,
                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}"),
                List.of()
        );
    }
}
