package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.McpFormat;

import java.nio.file.Path;
import java.util.Map;

@Component
public class StrictJsonMcpConfigRenderer implements AgentMcpConfigRenderer {
    private final ObjectMapper objectMapper = new ObjectMapper();



    @Override
    public McpFormat format() {
        return McpFormat.STRICT_JSON;
    }

    @Override
    public RenderedMcpConfig render(RenderRequest request) {
        Path configPath = request.configPath();
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode servers = root.putObject("mcpServers");
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting != null) {
                servers.set(ref, AgentMcpJson.toClaudeServer(objectMapper, setting));
            }
        }
        return new RenderedMcpConfig(
                Map.of(configPath, AgentMcpJson.write(objectMapper, root)),
                request.cliArgs(),
                Map.of("mcp_config_path", configPath.toString(), "mcp_refs", request.selectedRefs())
        );
    }
}
