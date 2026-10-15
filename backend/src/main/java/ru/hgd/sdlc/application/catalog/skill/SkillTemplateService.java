package ru.hgd.sdlc.application.catalog.skill;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillTemplateQueryUseCase;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Service
public class SkillTemplateService implements SkillTemplateQueryUseCase {
    private final AgentTemplateLoader agents;

    public SkillTemplateService(AgentTemplateLoader agents) {
        this.agents = agents;
    }

    public SkillTemplate loadTemplate(SkillProvider provider) {
        String resourcePath = agents.descriptor(provider.name()).getSkillTemplateResource();
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            throw new NotFoundException("Skill template not found for provider: " + provider.name().toLowerCase());
        }
        try {
            String template = resource.getContentAsString(StandardCharsets.UTF_8);
            List<FrontmatterField> summary = agents.descriptor(provider.id()).getSkillFrontmatter().stream()
                    .map(field -> new FrontmatterField(field.getField(), field.getMeaning())).toList();
            return new SkillTemplate(provider, template, summary);
        } catch (IOException ex) {
            throw new NotFoundException("Failed to read skill template for provider: " + provider.name().toLowerCase());
        }
    }

    public void validateAgent(String agent) {
        agents.descriptor(agent);
    }

    public List<String> requiredFrontmatter(SkillProvider provider) {
        return agents.descriptor(provider.id()).getSkillFrontmatter().stream()
                .filter(CodingAgentCatalogProperties.FrontmatterField::isRequired)
                .map(CodingAgentCatalogProperties.FrontmatterField::getField).toList();
    }

    public record SkillTemplate(
            SkillProvider provider,
            String template,
            List<FrontmatterField> frontmatterSummary
    ) {}

    public record FrontmatterField(String field, String meaning) {}
}
