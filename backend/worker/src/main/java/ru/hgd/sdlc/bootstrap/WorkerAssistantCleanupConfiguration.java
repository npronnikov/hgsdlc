package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.WorkerProcessResources;

class WorkerAssistantCleanupConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    WorkerWorkspaceCleanupExecutor workerAssistantWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, WorkerProcessResources processes,
            JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return WorkerWorkspaceCleanupExecutor.forAssistantConversations(queue, session, registry, processes.lease(),
                processes.processes(), processes.root(), jdbc, transactions);
    }
}
