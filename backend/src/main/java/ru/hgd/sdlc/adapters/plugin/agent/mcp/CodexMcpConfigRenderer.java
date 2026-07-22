package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
public class CodexMcpConfigRenderer implements AgentMcpConfigRenderer {
    @Override
    public boolean supportsAgent(String codingAgent) {
        return "codex".equalsIgnoreCase(codingAgent == null ? "" : codingAgent.trim());
    }

    @Override
    public RenderedMcpConfig render(RenderRequest request) {
        StringBuilder toml = new StringBuilder();
        toml.append("[features]\n");
        toml.append("multi_agent = true\n");
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting == null) {
                continue;
            }
            toml.append("\n[mcp_servers.").append(ref).append("]\n");
            toml.append("command = \"").append(escape(setting.config().path("command").asText())).append("\"\n");
            if (setting.config().has("args") && setting.config().get("args").isArray()) {
                toml.append("args = [");
                for (int i = 0; i < setting.config().get("args").size(); i++) {
                    if (i > 0) {
                        toml.append(", ");
                    }
                    toml.append("\"").append(escape(setting.config().get("args").get(i).asText())).append("\"");
                }
                toml.append("]\n");
            }
            if (setting.config().has("cwd")) {
                toml.append("cwd = \"")
                        .append(escape(resolveProjectRootPlaceholder(setting.config().get("cwd").asText(), request.projectRoot())))
                        .append("\"\n");
            }
        }
        Path configPath = Path.of(".codex-home/config.toml");
        return new RenderedMcpConfig(
                Map.of(configPath, toml.toString()),
                List.of(),
                Map.of("mcp_config_path", configPath.toString(), "mcp_refs", request.selectedRefs())
        );
    }

    private String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String resolveProjectRootPlaceholder(String value, Path projectRoot) {
        if (value == null) {
            return "";
        }
        return value.replace("${PROJECT_ROOT}", projectRoot.toAbsolutePath().normalize().toString());
    }
}
