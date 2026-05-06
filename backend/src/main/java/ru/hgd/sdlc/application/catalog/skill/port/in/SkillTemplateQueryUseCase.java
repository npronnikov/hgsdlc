package ru.hgd.sdlc.application.catalog.skill.port.in;

import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;

public interface SkillTemplateQueryUseCase {
    SkillTemplateService.SkillTemplate loadTemplate(SkillProvider provider);
}
