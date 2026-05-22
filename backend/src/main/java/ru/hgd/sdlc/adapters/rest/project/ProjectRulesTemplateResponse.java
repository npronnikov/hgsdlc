package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;

public record ProjectRulesTemplateResponse(
        @JsonProperty("provider") String provider,
        @JsonProperty("target_file") String targetFile,
        @JsonProperty("template") String template
) {
    public static ProjectRulesTemplateResponse from(ProjectRulesTemplateService.ProjectRulesTemplate template) {
        return new ProjectRulesTemplateResponse(
                template.provider().name().toLowerCase().replace('_', '-'),
                template.targetFile(),
                template.template()
        );
    }
}
