package ru.hgd.sdlc.adapters.rest.catalog.rule;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleTemplateQueryUseCase;
import ru.hgd.sdlc.domain.catalog.rule.RuleProvider;
import ru.hgd.sdlc.domain.shared.ValidationException;

@RestController
@RequestMapping("/api/rule-templates")
public class RuleTemplateController {
    private final RuleTemplateQueryUseCase templateQueryUseCase;

    public RuleTemplateController(RuleTemplateQueryUseCase templateQueryUseCase) {
        this.templateQueryUseCase = templateQueryUseCase;
    }

    @GetMapping("/{provider}")
    public RuleTemplateResponse getTemplate(@PathVariable String provider) {
        RuleProvider parsed;
        try {
            parsed = RuleProvider.from(provider);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported provider: " + provider);
        }
        var template = templateQueryUseCase.loadTemplate(parsed);
        return RuleTemplateResponse.from(template);
    }
}
