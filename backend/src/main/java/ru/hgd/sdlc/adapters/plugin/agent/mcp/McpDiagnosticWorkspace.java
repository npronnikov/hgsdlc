package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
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
                Map.of(name, withBearerHeader(setting)), List.of(name));
        var rendered = "opencode".equals(agent) ? OpenCodeDiagnosticConfig.render(json, request)
                : rendererFor(agent, setting.transport()).render(request);
        materializer.writeFiles(workspace, rendered);
        return rendered;
    }

    private AgentMcpConfigRenderer rendererFor(String agent, McpTransport transport) {
        if ("claude".equals(agent)) return CLAUDE;
        if ("codex".equals(agent) && transport == McpTransport.HTTP) return CODEX_HTTP;
        return renderers.stream().filter(renderer -> renderer.supportsAgent(agent)).findFirst()
                .orElseThrow(() -> new ValidationException("No MCP config renderer for " + agent));
    }

    private McpRunSnapshot.Setting withBearerHeader(McpRunSnapshot.Setting setting) {
        var auth = setting.config().at("/connection/auth");
        var token = auth.path("token");
        if (setting.transport() != McpTransport.HTTP || !"BEARER".equalsIgnoreCase(auth.path("type").asText())
                || !"PLAIN".equalsIgnoreCase(token.path("kind").asText()) || !token.hasNonNull("value")) {
            return setting;
        }
        ObjectNode config = setting.config().deepCopy();
        var header = config.withArray("headers").insertObject(0);
        header.put("name", "Authorization").putObject("value").put("kind", "PLAIN")
                .put("value", "Bearer " + token.path("value").asText());
        return new McpRunSnapshot.Setting(setting.transport(), config, setting.requiredEnv());
    }

    private static final ClaudeMcpConfigRenderer CLAUDE = new ClaudeMcpConfigRenderer() {
        @Override
        ObjectNode renderServer(McpRunSnapshot.Setting setting) {
            var server = super.renderServer(setting);
            if (setting.transport() == McpTransport.HTTP) server.put("type", "http");
            return server;
        }
    };

    private static final CodexMcpConfigRenderer CODEX_HTTP = new CodexMcpConfigRenderer() {
        @Override
        String escape(String value) {
            var quoted = TextNode.valueOf(value == null ? "" : value).toString();
            return quoted.substring(1, quoted.length() - 1).replace("\u007F", "\\u007F");
        }
    };
}
