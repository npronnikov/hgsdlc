package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.convert.ApplicationConversionService;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ApiWorkerModelCatalogConfigurationTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory()
                        .setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(ApiWorkerModelCatalogConfiguration.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(SettingsRepository.class, () -> mock(SettingsRepository.class));
    }

    @Test
    void startsWithoutCatalogStorageWhenCatalogIsDisabled() {
        context().run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean("workerModelCatalogStore");
            assertThatThrownBy(() -> context.getBean(RunModelResolutionService.class).loadModels("qwen"))
                    .isInstanceOfSatisfying(RunModelException.class, failure ->
                            assertThat(failure.getErrorCode()).isEqualTo("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE"));
        });
    }

    @Test
    void wiresSharedCatalogWithoutDiscoveryWhenEnabled() {
        context().withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class))
                .withPropertyValues("hgsdlc.worker.model-catalog.enabled=true",
                        "hgsdlc.worker.execution-profile-key=local")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .hasBean("workerModelCatalogStore")
                        .hasBean("sharedWorkerModelCatalog")
                        .doesNotHaveBean("unavailableWorkerModelCatalog")
                        .doesNotHaveBean("workerModelDiscovery"));
    }
}
