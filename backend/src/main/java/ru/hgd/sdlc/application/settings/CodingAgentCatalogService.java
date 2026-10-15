package ru.hgd.sdlc.application.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CodingAgentCatalogService {
    private final AgentTemplateLoader defaults;
    private final List<AgentMcpConfigRenderer> mcpRenderers;

    public Catalog catalog() {
        List<Agent> agents = defaults.supportedAgents().stream().map(this::describe).toList();
        return new Catalog(defaults.defaultCodingAgent(), agents,
                defaults.reservedRepositoryAliases().stream().sorted().toList());
    }

    private Agent describe(String id) {
        CodingAgentCatalogProperties.Descriptor descriptor = defaults.descriptor(id);
        if (descriptor == null || descriptor.getLabel() == null || descriptor.getLabel().isBlank()
                || descriptor.getSubagentLanguage() == null || descriptor.getSubagentLanguage().isBlank()
                || descriptor.getSubagentFileExtension() == null || descriptor.getSubagentFileExtension().isBlank()) {
            throw new ValidationException("Missing runtime.agent-descriptors." + id);
        }
        return new Agent(id, descriptor.getLabel(), descriptor.getSubagentLanguage(),
                descriptor.getSubagentFileExtension(),
                defaults.settingsPath(Path.of(""), id).toString().replace('\\', '/'),
                mcpRenderers.stream().anyMatch(renderer -> renderer.format() == descriptor.getMcp().getFormat()));
    }

    public record Catalog(String defaultCodingAgent, List<Agent> agents, List<String> reservedRepositoryAliases) {
    }

    public record Agent(String id, String label, String subagentLanguage, String subagentFileExtension,
                        String settingsPath,
                        boolean mcpPreviewSupported) {
    }
}
