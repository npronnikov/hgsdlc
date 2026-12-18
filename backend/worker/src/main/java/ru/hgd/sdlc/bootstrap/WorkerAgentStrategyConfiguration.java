package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.RunSkillMaterializerAdapter;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;

@Import({
        WorkerPromptConfiguration.class,
        AgentCatalogPersistenceConfiguration.class,
        CodingAgentStrategyConfiguration.class,
        CatalogContentResolver.class,
        SkillPackageService.class,
        PageSkillResolver.class,
        RunSkillMaterializerAdapter.class,
        InstructionTemplateRenderer.class,
        RepositoryRulesBootstrapSection.class,
        SettingsNormalizer.class,
        AgentTemplateLoader.class,
        AgentWorkspaceSettings.class
})
public class WorkerAgentStrategyConfiguration {
}
