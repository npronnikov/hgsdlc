package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.WorkerProcessResources;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerRuntimeConfiguration.RuntimeRole.class)
@ConditionalOnProperty(name = {"hgsdlc.worker.enabled", "hgsdlc.worker.schema-v2.enabled"}, havingValue = "true")
class WorkerWorkspaceCleanupConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    WorkerWorkspaceCleanupExecutor workerWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, WorkerProcessResources processes,
            CatalogMirrorAccess mirror, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new WorkerWorkspaceCleanupExecutor(queue, session, registry, processes.lease(), processes.processes(),
                mirror, processes.root(), jdbc, transactions);
    }
}
