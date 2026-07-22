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

class QwenMcpConfigRendererTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final QwenMcpConfigRenderer renderer = new QwenMcpConfigRenderer();

    @Test
    void qwenSettingsContainsOnlySelectedServersAndAllowlist() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "qwen",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of("github", setting("npx"), "docs", setting("docs-mcp")),
                List.of("github")
        ));

        JsonNode root = objectMapper.readTree(rendered.filesToWrite().get(Path.of(".qwen/settings.json")));
        Assertions.assertTrue(root.path("mcpServers").has("github"));
        Assertions.assertFalse(root.path("mcpServers").has("docs"));
        Assertions.assertEquals("github", root.path("mcp").path("allowed").get(0).asText());
    }

    private McpRunSnapshot.Setting setting(String command) throws Exception {
        return new McpRunSnapshot.Setting(
                McpTransport.STDIO,
                objectMapper.readTree("{\"command\":\"" + command + "\"}"),
                List.of()
        );
    }
}
