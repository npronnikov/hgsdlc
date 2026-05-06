package ru.hgd.sdlc.application.catalog.rule;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleTemplateQueryUseCase;
import ru.hgd.sdlc.domain.catalog.rule.RuleProvider;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
public class RuleTemplateService implements RuleTemplateQueryUseCase {
    private final Map<RuleProvider, List<FrontmatterField>> summaryByProvider;
    private final Map<RuleProvider, List<String>> requiredFrontmatter;

    public RuleTemplateService() {
        this.summaryByProvider = buildSummary();
        this.requiredFrontmatter = buildRequiredFrontmatter();
    }

    public RuleTemplate loadTemplate(RuleProvider provider) {
        String fileName = provider.name().toLowerCase().replace('_', '-') + ".md";
        ClassPathResource resource = new ClassPathResource("rule-templates/" + fileName);
        if (!resource.exists()) {
            throw new NotFoundException("Rule template not found for provider: " + provider.name().toLowerCase());
        }
        try {
            String template = resource.getContentAsString(StandardCharsets.UTF_8);
            List<FrontmatterField> summary = summaryByProvider.getOrDefault(provider, List.of());
            return new RuleTemplate(provider, template, summary);
        } catch (IOException ex) {
            throw new NotFoundException("Failed to read rule template for provider: " + provider.name().toLowerCase());
        }
    }

    public List<String> requiredFrontmatter(RuleProvider provider) {
        return requiredFrontmatter.getOrDefault(provider, List.of());
    }

    private Map<RuleProvider, List<FrontmatterField>> buildSummary() {
        Map<RuleProvider, List<FrontmatterField>> summary = new EnumMap<>(RuleProvider.class);
        summary.put(RuleProvider.CLAUDE, List.of(
                new FrontmatterField("paths", "Paths where this rule applies")
        ));
        return summary;
    }

    private Map<RuleProvider, List<String>> buildRequiredFrontmatter() {
        Map<RuleProvider, List<String>> required = new EnumMap<>(RuleProvider.class);
        required.put(RuleProvider.QWEN, List.of());
        required.put(RuleProvider.GIGACODE, List.of());
        required.put(RuleProvider.CLAUDE, List.of());
        return required;
    }

    public record RuleTemplate(
            RuleProvider provider,
            String template,
            List<FrontmatterField> frontmatterSummary
    ) {}

    public record FrontmatterField(String field, String meaning) {}
}
