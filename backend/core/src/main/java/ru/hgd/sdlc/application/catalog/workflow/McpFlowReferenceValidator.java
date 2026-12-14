package ru.hgd.sdlc.application.catalog.workflow;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;

import java.util.ArrayList;
import java.util.List;

@Service
public class McpFlowReferenceValidator {
    private final McpServerSettingsRepository mcpServerSettingsRepository;

    public McpFlowReferenceValidator(McpServerSettingsRepository mcpServerSettingsRepository) {
        this.mcpServerSettingsRepository = mcpServerSettingsRepository;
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
                var mcpServer = mcpServerSettingsRepository.findByCanonicalName(normalizedRef).orElse(null);
                if (mcpServer == null) {
                    missingMcpServers.add(normalizedRef);
                } else if (!mcpServer.isEnabled()) {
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
