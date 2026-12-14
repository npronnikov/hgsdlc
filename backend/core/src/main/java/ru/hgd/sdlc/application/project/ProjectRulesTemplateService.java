package ru.hgd.sdlc.application.project;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.support.AgentRulesFile;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Service
public class ProjectRulesTemplateService {

    public ProjectRulesTemplate loadTemplate(SkillProvider provider) {
        String fileName = provider.name().toLowerCase().replace('_', '-') + ".md";
        ClassPathResource resource = new ClassPathResource("project-rules-templates/" + fileName);
        if (!resource.exists()) {
            throw new NotFoundException("Project rules template not found for provider: " + provider.name().toLowerCase());
        }
        try {
            return new ProjectRulesTemplate(
                    provider,
                    AgentRulesFile.forAgent(provider.name().toLowerCase()),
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
