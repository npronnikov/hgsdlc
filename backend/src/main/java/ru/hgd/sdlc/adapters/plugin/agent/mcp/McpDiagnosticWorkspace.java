package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
class McpDiagnosticWorkspace {
    private final ObjectMapper json;
    private final McpWorkspaceMaterializer materializer;
    private final List<AgentMcpConfigRenderer> renderers;

    RenderedMcpConfig materialize(String agent, Path workspace, String name, McpRunSnapshot.Setting setting) {
        Path projectRoot = workspace.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
        try {
            Files.createDirectories(projectRoot);
        } catch (IOException ex) {
            throw new ValidationException("Failed to prepare MCP project root");
        }
        var request = new AgentMcpConfigRenderer.RenderRequest(agent, projectRoot, workspace,
                Map.of(name, setting), List.of(name));
        var rendered = "opencode".equals(agent) ? OpenCodeDiagnosticConfig.render(json, request)
                : rendererFor(agent).render(request);
        materializer.writeFiles(workspace, rendered);
        return rendered;
    }

    private AgentMcpConfigRenderer rendererFor(String agent) {
        return renderers.stream().filter(renderer -> renderer.supportsAgent(agent)).findFirst()
                .orElseThrow(() -> new ValidationException("No MCP config renderer for " + agent));
    }
}
