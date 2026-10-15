package ru.hgd.sdlc.application.project;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Service
public class ProjectRulesTemplateService {
    private final AgentTemplateLoader agents;

    public ProjectRulesTemplateService(AgentTemplateLoader agents) {
        this.agents = agents;
    }

    public ProjectRulesTemplate loadTemplate(SkillProvider provider) {
        String resourcePath = agents.descriptor(provider.name()).getRulesTemplateResource();
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new NotFoundException("Project rules template not configured for provider: " + provider.name());
        }
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            throw new NotFoundException("Project rules template not found for provider: " + provider.name().toLowerCase());
        }
        try {
            return new ProjectRulesTemplate(
                    provider,
                    agents.rulesFile(provider.name()),
                    resource.getContentAsString(StandardCharsets.UTF_8)
            );
        } catch (IOException ex) {
            throw new NotFoundException("Failed to read project rules template for provider: " + provider.name().toLowerCase());
        }
    }

    public record ProjectRulesTemplate(
            SkillProvider provider,
            String targetFile,
            String template
    ) {
    }
}
