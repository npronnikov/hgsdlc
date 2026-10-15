package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.McpFormat;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.nio.file.Path;
import java.util.Map;

@Component
public class AllowedJsonMcpConfigRenderer implements AgentMcpConfigRenderer {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public McpFormat format() {
        return McpFormat.ALLOWED_JSON;
    }

    @Override
    public RenderedMcpConfig render(RenderRequest request) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode servers = root.putObject("mcpServers");
        ObjectNode mcp = root.putObject("mcp");
        ArrayNode allowed = mcp.putArray("allowed");
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting == null) {
                continue;
            }
            servers.set(ref, AgentMcpJson.toQwenServer(objectMapper, setting));
            allowed.add(ref);
        }
        Path settingsPath = request.configPath();
        return new RenderedMcpConfig(
                Map.of(settingsPath, AgentMcpJson.write(objectMapper, root)),
                request.cliArgs(),
                Map.of("mcp_config_path", LogicalPathUtil.toSlashString(settingsPath), "mcp_refs", request.selectedRefs())
        );
    }

}
