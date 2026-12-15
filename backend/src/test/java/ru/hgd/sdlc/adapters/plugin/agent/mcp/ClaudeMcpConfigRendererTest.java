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

class ClaudeMcpConfigRendererTest {
    private final ClaudeMcpConfigRenderer renderer = new ClaudeMcpConfigRenderer();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void claudeEmptyConfigStillUsesStrictMode() {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "claude",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of(),
                List.of()
        ));

        String json = rendered.filesToWrite().values().iterator().next().replaceAll("\\s+", "");
        Assertions.assertEquals("{\"mcpServers\":{}}", json);
        Assertions.assertTrue(rendered.additionalCliArgs().contains("--strict-mcp-config"));
        Assertions.assertTrue(rendered.additionalCliArgs().contains("--mcp-config"));
    }

    @Test
    void claudeStreamableHttpServerIncludesExplicitHttpType() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "claude",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("docs", remoteSetting(McpTransport.STREAMABLE_HTTP, "STREAMABLE_HTTP")),
                List.of("docs")
        ));

        String json = rendered.filesToWrite().values().iterator().next().replaceAll("\\s+", "");
        Assertions.assertTrue(json.contains("\"type\":\"http\""));
        Assertions.assertTrue(json.contains("\"url\":\"https://mcp.example.com/mcp\""));
        Assertions.assertFalse(json.contains("\"command\""));
    }

    @Test
    void claudeLegacyHttpServerOmitsType() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "claude",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("docs", remoteSetting(McpTransport.HTTP, "REMOTE_ENDPOINT")),
                List.of("docs")
        ));

        String json = rendered.filesToWrite().values().iterator().next().replaceAll("\\s+", "");
        Assertions.assertTrue(json.contains("\"url\":\"https://mcp.example.com/mcp\""));
        Assertions.assertFalse(json.contains("\"type\":\"http\""));
    }

    private McpRunSnapshot.Setting remoteSetting(McpTransport transport, String connectionType) throws Exception {
        return new McpRunSnapshot.Setting(
                transport,
                objectMapper.readTree("""
                        {
                          "server_name": "docs",
                          "connection": {
                            "type": "%s",
                            "url": "https://mcp.example.com/mcp",
                            "auth": { "type": "NONE" }
                          }
                        }
                        """.formatted(connectionType)),
                List.of()
        );
    }
}
