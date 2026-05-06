package ru.hgd.sdlc.application.catalog.rule.port.in;

import ru.hgd.sdlc.application.catalog.rule.RuleTemplateService;
import ru.hgd.sdlc.domain.catalog.rule.RuleProvider;

public interface RuleTemplateQueryUseCase {
    RuleTemplateService.RuleTemplate loadTemplate(RuleProvider provider);
}
