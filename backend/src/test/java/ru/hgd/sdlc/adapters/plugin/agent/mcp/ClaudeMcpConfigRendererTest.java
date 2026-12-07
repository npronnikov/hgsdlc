package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class ClaudeMcpConfigRendererTest {
    private final ClaudeMcpConfigRenderer renderer = new ClaudeMcpConfigRenderer();

    @Test
    void runAndDiagnosticKeepTheirRespectiveRemoteTransportFormats(@TempDir Path workspace) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var http = new McpRunSnapshot.Setting(McpTransport.HTTP, mapper.readTree("""
                {"connection":{"type":"HTTP","url":"https://example.test/mcp"}}
                """), List.of());
        var rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest("claude", Path.of("/work"),
                Path.of("/work"), Map.of("remote", http), List.of("remote")));

        var config = mapper.readTree(rendered.filesToWrite().values().iterator().next());
        Assertions.assertTrue(config.at("/mcpServers/remote/type").isMissingNode());
        var root = new McpWorkspaceMaterializer(mapper, List.of(renderer));
        var diagnostic = new McpDiagnosticWorkspace(mapper, root, List.of(renderer)).materialize("claude", workspace, "remote", http);
        config = mapper.readTree(diagnostic.filesToWrite().values().iterator().next());
        Assertions.assertEquals("http", config.at("/mcpServers/remote/type").asText());
    }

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
