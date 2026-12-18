package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerModelCatalogStoreImpl;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.CodingAgentCheckService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.SharedWorkerModelCatalog;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.time.Duration;

@Import({RunModelResolutionService.class, RunModelCatalogConfiguration.SharedCatalog.class})
public class RunModelCatalogConfiguration {
    @Conditional(WorkerExecutionMode.V2Schema.class)
    static class SharedCatalog {
        @Bean
        RuntimeModelSelection runtimeModelSelection(AgentWorkspaceSettings agents, WorkerSettingQueries settings,
                @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile) {
            return new RuntimeModelSelection(agents, settings, executionProfile);
        }

        @Bean
        WorkerModelCatalogStore workerModelCatalogStore(JdbcTemplate jdbc, ObjectMapper mapper,
                @Value("${runtime.model-names-cache.ttl:24h}") Duration ttl, ApplicationEventPublisher events) {
            return new WorkerModelCatalogStoreImpl(jdbc, mapper, ttl, Duration.ofMinutes(2), Duration.ofSeconds(45), events);
        }

        @Bean
        @Primary
        CodingAgentModelCatalogPort sharedWorkerModelCatalog(RuntimeModelSelection selections,
                WorkerModelCatalogStore store, ObjectProvider<WorkerModelCatalogRefresh> refreshes,
                WorkerSettingQueries settings) {
            return new SharedWorkerModelCatalog(selections, store, refreshes, settings);
        }

        @Bean
        CodingAgentCheckService codingAgentCheckService(RuntimeModelSelection selections,
                WorkerModelCatalogStore store, WorkerSettingQueries settings) {
            return new CodingAgentCheckService(selections, store, settings);
        }
    }
}
