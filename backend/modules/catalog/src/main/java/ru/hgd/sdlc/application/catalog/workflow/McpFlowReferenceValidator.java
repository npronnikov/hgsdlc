package ru.hgd.sdlc.application.catalog.workflow;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.mcp.McpReferenceQueries;

import java.util.ArrayList;
import java.util.List;

@Service
public class McpFlowReferenceValidator {
    private final McpReferenceQueries mcpReferences;

    public McpFlowReferenceValidator(McpReferenceQueries mcpReferences) {
        this.mcpReferences = mcpReferences;
    }

    public List<String> validate(FlowModel model) {
        List<String> missingMcpServers = new ArrayList<>();
        List<String> disabledMcpServers = new ArrayList<>();
        for (NodeModel node : model.getNodes()) {
            if (node.getMcpRefs() == null || node.getMcpRefs().isEmpty()) {
                continue;
            }
            for (String mcpRef : node.getMcpRefs()) {
                String normalizedRef = normalize(mcpRef);
                if (normalizedRef == null) {
                    continue;
                }
                Boolean enabled = mcpReferences.findGlobalEnabled(normalizedRef).orElse(null);
                if (enabled == null) {
                    missingMcpServers.add(normalizedRef);
                } else if (!enabled) {
                    disabledMcpServers.add(normalizedRef);
                }
            }
        }

        List<String> errors = new ArrayList<>();
        if (!missingMcpServers.isEmpty()) {
            errors.add("Referenced MCP servers not found: " + String.join(", ", missingMcpServers));
        }
        if (!disabledMcpServers.isEmpty()) {
            errors.add("Referenced MCP servers disabled: " + String.join(", ", disabledMcpServers));
        }
        return errors;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }
}
