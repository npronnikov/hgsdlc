package ru.hgd.sdlc.application.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CodingAgentCatalogService {
    private final AgentTemplateLoader defaults;
    private final List<AgentMcpConfigRenderer> mcpRenderers;

    public Catalog catalog() {
        List<Agent> agents = defaults.supportedAgents().stream().map(this::describe).toList();
        return new Catalog(defaults.defaultCodingAgent(), agents, RepositoryAlias.reservedNames().stream().sorted().toList());
    }

    private Agent describe(String id) {
        CodingAgentCatalogProperties.Descriptor descriptor = defaults.descriptor(id);
        if (descriptor == null || descriptor.getLabel() == null || descriptor.getLabel().isBlank()
                || descriptor.getSubagentLanguage() == null || descriptor.getSubagentLanguage().isBlank()
                || descriptor.getSubagentFileExtension() == null || descriptor.getSubagentFileExtension().isBlank()
                || descriptor.getSubagentTemplateResource() == null || descriptor.getSubagentTemplateResource().isBlank()) {
            throw new ValidationException("Missing runtime.agent-descriptors." + id);
        }
        String template;
        try {
            template = new ClassPathResource(descriptor.getSubagentTemplateResource()).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to load subagent template for " + id);
        }
        return new Agent(id, descriptor.getLabel(), descriptor.getSubagentLanguage(),
                descriptor.getSubagentFileExtension(), template,
                defaults.settingsPath(Path.of(""), id).toString().replace('\\', '/'),
                descriptor.getRulesTemplateResource() != null
                        && new ClassPathResource(descriptor.getRulesTemplateResource()).exists(),
                mcpRenderers.stream().anyMatch(renderer -> renderer.supportsAgent(id)));
    }

    public record Catalog(String defaultCodingAgent, List<Agent> agents, List<String> reservedRepositoryAliases) {
    }

    public record Agent(String id, String label, String subagentLanguage, String subagentFileExtension,
                        String subagentTemplate, String settingsPath, boolean rulesTemplateSupported,
                        boolean mcpPreviewSupported) {
    }
}
