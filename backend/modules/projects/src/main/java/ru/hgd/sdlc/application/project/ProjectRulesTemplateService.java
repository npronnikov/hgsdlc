package ru.hgd.sdlc.application.project;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.support.AgentRulesFile;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Service
public class ProjectRulesTemplateService {

    public java.util.List<ProjectRulesTemplate> listTemplates() {
        return AgentRulesFile.providers().stream().sorted().map(this::loadTemplate).toList();
    }

    public ProjectRulesTemplate loadTemplate(String provider) {
        String targetFile = AgentRulesFile.forAgent(provider);
        String fileName = provider.toLowerCase(java.util.Locale.ROOT).replace('_', '-') + ".md";
        ClassPathResource resource = new ClassPathResource("project-rules-templates/" + fileName);
        if (!resource.exists()) {
            throw new NotFoundException("Project rules template not found for provider: " + provider.toLowerCase(java.util.Locale.ROOT));
        }
        try {
            return new ProjectRulesTemplate(
                    provider,
                    targetFile,
                    resource.getContentAsString(StandardCharsets.UTF_8)
            );
        } catch (IOException ex) {
            throw new NotFoundException("Failed to read project rules template for provider: " + provider.toLowerCase(java.util.Locale.ROOT));
        }
    }

    public record ProjectRulesTemplate(
            String provider,
            String targetFile,
            String template
    ) {
    }
}
