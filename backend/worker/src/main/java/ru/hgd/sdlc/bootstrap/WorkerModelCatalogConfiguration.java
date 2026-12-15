package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpAgentModelProbe;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
public class WorkerModelCatalogConfiguration {
    @Bean
    WorkerModelDiscovery workerModelDiscovery(WorkerRegistrationSession session, SettingsRepository settings,
            RuntimeModelSelection selections, WorkerModelCatalogStore store,
            ObjectProvider<AcpModelCatalogProbe> probes, AcpProcessLauncher launcher,
            AcpProcessManager processes, RunWorkspaceBootstrap workspace, JobRegistry jobs) {
        var probe = probes.getIfAvailable(() -> new AcpAgentModelProbe(
                launcher, processes, workspace));
        jobs.track(SystemJobs.WORKER_MODEL_DISCOVERY, SystemJobs.MODEL_DISCOVERY_INTERVAL::toString);
        return new WorkerModelDiscovery(session, settings, selections, store, probe);
    }
}
