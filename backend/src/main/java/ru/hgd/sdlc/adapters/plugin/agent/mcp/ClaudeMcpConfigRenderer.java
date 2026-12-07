package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
public class ClaudeMcpConfigRenderer implements AgentMcpConfigRenderer {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean supportsAgent(String codingAgent) {
        return "claude".equalsIgnoreCase(codingAgent == null ? "" : codingAgent.trim());
    }

    ObjectNode renderServer(McpRunSnapshot.Setting setting) {
        return AgentMcpJson.toClaudeServer(objectMapper, setting);
    }

    @Override
    public RenderedMcpConfig render(RenderRequest request) {
        Path configPath = Path.of(".hgsdlc/mcp/claude-mcp.json");
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode servers = root.putObject("mcpServers");
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting != null) {
                servers.set(ref, renderServer(setting));
            }
        }
        return new RenderedMcpConfig(
                Map.of(configPath, AgentMcpJson.write(objectMapper, root)),
                List.of("--mcp-config", request.configRoot().resolve(configPath).toString(), "--strict-mcp-config"),
                Map.of("mcp_config_path", configPath.toString(), "mcp_refs", request.selectedRefs())
        );
    }
}
