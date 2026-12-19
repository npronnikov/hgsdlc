package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.convert.ApplicationConversionService;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelQueries;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ApiWorkerModelCatalogConfigurationTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory()
                        .setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(ApiWorkerModelCatalogConfiguration.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(AgentWorkspaceSettings.class, () -> mock(AgentWorkspaceSettings.class))
                .withBean(SettingsRepository.class, () -> mock(SettingsRepository.class));
    }

    @Test
    void wiresSharedCatalogWithoutLegacyFlagsOrLocalDiscovery() {
        context().withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class))
                .withPropertyValues("hgsdlc.worker.execution-profile-key=local")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .hasBean("workerModelCatalogStore")
                        .hasBean("sharedWorkerModelCatalog")
                        .hasSingleBean(CodingAgentModelCatalogPort.class)
                        .doesNotHaveBean(WorkerModelCatalogRefresh.class)
                        .hasBean("codingAgentCheckService")
                        .hasSingleBean(CodingAgentCheckQueries.class)
                        .hasSingleBean(CodingAgentModelQueries.class)
                        .hasSingleBean(CodingAgentModelCatalogCommands.class)
                        .doesNotHaveBean("unavailableWorkerModelCatalog")
                        .doesNotHaveBean("workerModelDiscovery"));
    }
}
