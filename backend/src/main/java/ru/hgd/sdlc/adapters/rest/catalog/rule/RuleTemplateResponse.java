package ru.hgd.sdlc.adapters.rest.catalog.rule;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.catalog.rule.RuleTemplateService;

import java.util.List;

public record RuleTemplateResponse(
        @JsonProperty("provider") String provider,
        @JsonProperty("template") String template,
        @JsonProperty("frontmatterSummary") List<FrontmatterField> frontmatterSummary
) {
    public static RuleTemplateResponse from(RuleTemplateService.RuleTemplate template) {
        List<FrontmatterField> summary = template.frontmatterSummary().stream()
                .map(field -> new FrontmatterField(field.field(), field.meaning()))
                .toList();
        return new RuleTemplateResponse(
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
