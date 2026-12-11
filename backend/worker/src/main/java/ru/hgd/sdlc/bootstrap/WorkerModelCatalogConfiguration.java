package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
@ConditionalOnProperty(name = "hgsdlc.worker.model-catalog.enabled", havingValue = "true")
public class WorkerModelCatalogConfiguration {
    @Bean
    WorkerModelDiscovery workerModelDiscovery(WorkerRegistrationSession session, SettingsRepository settings,
            ExecutionModelProfiles profiles, WorkerModelCatalogStore store,
            ObjectProvider<AcpCodingAgentModelCatalogAdapter> adapters, AcpProcessLauncher launcher,
            AcpProcessManager processes, RunWorkspaceBootstrap workspace) {
        var discovery = adapters.getIfAvailable(() -> new AcpCodingAgentModelCatalogAdapter(
                launcher, processes, workspace, Duration.ofHours(24), Duration.ofHours(1)));
        return new WorkerModelDiscovery(session, settings, profiles, store, discovery::probeModels);
    }
}
