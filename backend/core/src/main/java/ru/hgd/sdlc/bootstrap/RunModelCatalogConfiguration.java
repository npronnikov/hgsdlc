package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerModelCatalogStoreImpl;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.SharedWorkerModelCatalog;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.time.Duration;

@Import({RunModelResolutionService.class, RunModelCatalogConfiguration.SharedCatalog.class})
public class RunModelCatalogConfiguration {
    @Conditional(WorkerExecutionMode.Managed.class)
    @ConditionalOnProperty(name = "hgsdlc.worker.model-catalog.enabled", havingValue = "true")
    static class SharedCatalog {
        @Bean
        ExecutionModelProfiles executionModelProfiles(SettingsRepository settings, ObjectMapper mapper,
                @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile,
                @Value("${hgsdlc.worker.credential-scope-key:default}") String credentialScope) {
            return new ExecutionModelProfiles(settings, mapper, executionProfile, credentialScope);
        }

        @Bean
        WorkerModelCatalogStore workerModelCatalogStore(JdbcTemplate jdbc, ObjectMapper mapper,
                @Value("${runtime.model-names-cache.ttl:24h}") Duration ttl) {
            return new WorkerModelCatalogStoreImpl(jdbc, mapper, ttl, Duration.ofMinutes(2), Duration.ofSeconds(45));
        }

        @Bean
        @Primary
        CodingAgentModelCatalogPort sharedWorkerModelCatalog(ExecutionModelProfiles profiles,
                WorkerModelCatalogStore store) {
            return new SharedWorkerModelCatalog(profiles, store);
        }
    }
}
