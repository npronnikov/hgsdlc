package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.assistant.RunSkillMaterializerAdapter;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.CatalogSourceSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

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
    @Bean
    CatalogSourceSettings catalogSourceSettings(SettingsRepository repository) {
        var settings = new WorkerExecutionSettings(repository::findById);
        return new CatalogSourceSettings() {
            @Override
            public String getWorkspaceRoot() {
                return settings.workspaceRoot();
            }

            @Override
            public String getCatalogRepoUrl() {
                return settings.catalogRepoUrl();
            }
        };
    }
}
