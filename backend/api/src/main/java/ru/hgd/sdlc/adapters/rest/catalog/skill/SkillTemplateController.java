package ru.hgd.sdlc.adapters.rest.catalog.skill;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillTemplateQueryUseCase;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.shared.ValidationException;

@RestController
@RequestMapping("/api/skill-templates")
public class SkillTemplateController {
    private final SkillTemplateQueryUseCase templateQueryUseCase;

    public SkillTemplateController(SkillTemplateQueryUseCase templateQueryUseCase) {
        this.templateQueryUseCase = templateQueryUseCase;
    }

    @GetMapping("/{provider}")
    public SkillTemplateResponse getTemplate(@PathVariable String provider) {
        SkillProvider parsed;
        try {
            parsed = SkillProvider.from(provider);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported provider: " + provider);
        }
        return SkillTemplateResponse.from(templateQueryUseCase.loadTemplate(parsed));
    }
}
