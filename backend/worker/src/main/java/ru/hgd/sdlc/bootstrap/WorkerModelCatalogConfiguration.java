package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpAgentModelProbe;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
@Import(WorkerModelCatalogController.class)
public class WorkerModelCatalogConfiguration {
    @Bean
    WorkerModelDiscovery workerModelDiscovery(WorkerRegistrationSession session, WorkerSettingQueries settings,
            RuntimeModelSelection selections, WorkerModelCatalogStore store,
            ObjectProvider<AcpModelCatalogProbe> probes, AcpProcessLauncher launcher,
            AcpProcessManager processes, RunWorkspaceBootstrap workspace) {
        var probe = probes.getIfAvailable(() -> new AcpAgentModelProbe(
                launcher, processes, workspace));
        return new WorkerModelDiscovery(session, settings, selections, store, probe);
    }
}
