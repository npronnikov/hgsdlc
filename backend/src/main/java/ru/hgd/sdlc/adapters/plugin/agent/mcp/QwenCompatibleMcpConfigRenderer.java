package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

abstract class QwenCompatibleMcpConfigRenderer implements AgentMcpConfigRenderer {
    private final ObjectMapper objectMapper = new ObjectMapper();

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
            servers.set(ref, AgentMcpJson.toClaudeServer(objectMapper, setting));
            allowed.add(ref);
        }
        Path settingsPath = settingsPath();
        return new RenderedMcpConfig(
                Map.of(settingsPath, AgentMcpJson.write(objectMapper, root)),
                List.of(),
                Map.of("mcp_config_path", settingsPath.toString(), "mcp_refs", request.selectedRefs())
        );
    }

    protected abstract Path settingsPath();
}
