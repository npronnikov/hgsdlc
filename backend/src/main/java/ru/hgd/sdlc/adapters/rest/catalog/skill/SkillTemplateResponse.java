package ru.hgd.sdlc.adapters.rest.catalog.skill;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;

import java.util.List;

public record SkillTemplateResponse(
        @JsonProperty("provider") String provider,
        @JsonProperty("template") String template,
        @JsonProperty("frontmatterSummary") List<FrontmatterField> frontmatterSummary
) {
    public static SkillTemplateResponse from(SkillTemplateService.SkillTemplate template) {
        List<FrontmatterField> summary = template.frontmatterSummary().stream()
                .map(field -> new FrontmatterField(field.field(), field.meaning()))
                .toList();
        return new SkillTemplateResponse(
                template.provider().name().toLowerCase().replace('_', '-'),
                template.template(),
                summary
        );
    }

    public record FrontmatterField(
            @JsonProperty("field") String field,
            @JsonProperty("meaning") String meaning
    ) {}
}
