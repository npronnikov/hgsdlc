package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class ClaudeMcpConfigRendererTest {
    private final ClaudeMcpConfigRenderer renderer = new ClaudeMcpConfigRenderer();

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
}
