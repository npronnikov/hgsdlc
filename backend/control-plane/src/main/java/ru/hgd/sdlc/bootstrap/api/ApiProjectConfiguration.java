package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.project.ProjectController;
import ru.hgd.sdlc.adapters.rest.project.ProjectRestMapper;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.ProjectRulesTemplateService;
import ru.hgd.sdlc.application.project.ProjectScmProviderValidator;
import ru.hgd.sdlc.application.project.ProjectService;

@Import({ProjectController.class, ProjectRestMapper.class, ProjectService.class, ProjectScmProviderValidator.class,
        ApiLaunchProfileConfiguration.class, ProjectCommitSettingsService.class, ProjectRulesTemplateService.class,
        ProjectPublicationTemplateService.class, InstructionTemplateRenderer.class, RepositoryRulesBootstrapSection.class})
class ApiProjectConfiguration {
}
