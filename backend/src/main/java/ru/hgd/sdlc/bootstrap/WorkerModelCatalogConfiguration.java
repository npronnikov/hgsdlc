package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerModelCatalogStoreImpl;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.service.SharedWorkerModelCatalog;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerExecutionMode.Managed.class)
@ConditionalOnProperty(name = "hgsdlc.worker.model-catalog.enabled", havingValue = "true")
class WorkerModelCatalogConfiguration {
    @Bean
    ExecutionModelProfiles executionModelProfiles(SystemSettingStore settings, ObjectMapper mapper,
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

    @Bean
    @Conditional(WorkerRuntimeConfiguration.RuntimeRole.class)
    WorkerModelDiscovery workerModelDiscovery(WorkerRegistrationSession session, SystemSettingStore settings,
            ExecutionModelProfiles profiles, WorkerModelCatalogStore store,
            ObjectProvider<AcpCodingAgentModelCatalogAdapter> adapters, AcpProcessLauncher launcher,
            AcpProcessManager processes, RunWorkspaceBootstrap workspace) {
        var discovery = adapters.getIfAvailable(() -> new AcpCodingAgentModelCatalogAdapter(
                launcher, processes, workspace, Duration.ofHours(24), Duration.ofHours(1)));
        return new WorkerModelDiscovery(session, settings, profiles, store, discovery::probeModels);
    }
}
