package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.WorkerProcessResources;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@Conditional(RuntimeRole.class)
public class WorkerWorkspaceCleanupConfiguration {
    @Bean
    WorkerWorkspaceCleanupJob workerWorkspaceCleanupJob(WorkerRegistrationSession session,
            WorkerWorkspaceCleanupExecutor queue, JobRegistry jobRegistry) {
        var job = new WorkerWorkspaceCleanupJob(session::identity, queue::poll);
        jobRegistry.fixedDelay(SystemJobs.WORKSPACE_CLEANUP_QUEUE, job::scheduled);
        return job;
    }

    @Bean
    WorkerWorkspaceCleanupExecutor workerWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, WorkerProcessResources processes,
            JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new WorkerWorkspaceCleanupExecutor(queue, session, registry, processes.lease(), processes.processes(),
                processes.root(), jdbc, transactions);
    }
}
