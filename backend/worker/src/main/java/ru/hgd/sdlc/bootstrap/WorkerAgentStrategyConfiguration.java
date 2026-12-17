package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.RunSkillMaterializerAdapter;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;

@Import({
        WorkerPromptConfiguration.class,
        AgentCatalogPersistenceConfiguration.class,
        CodingAgentStrategyConfiguration.class,
        CatalogContentResolver.class,
        SkillPackageService.class,
        PageSkillResolver.class,
        RunSkillMaterializerAdapter.class
})
public class WorkerAgentStrategyConfiguration {
}
