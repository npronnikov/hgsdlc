package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWorkspaceCleanupController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.OpenCodeSessionCleanup;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupSchedule;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanup;
import ru.hgd.sdlc.application.settings.SettingsWriteOperations;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.WorkerProcessResources;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

@Import({CatalogMirrorAccess.class, CatalogMirrorCleanup.class, PublicationPersistenceConfiguration.class,
        SystemSettingStore.class, SettingsWriteOperations.class, WorkerWorkspaceCleanupController.class})
@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class})
public class WorkerWorkspaceCleanupConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    WorkerWorkspaceCleanupJob workerWorkspaceCleanupJob(WorkerRegistrationSession session,
            WorkerWorkspaceCleanupExecutor queue, ObjectProvider<OwnedRunWorkspaceRetention> retention) {
        return new WorkerWorkspaceCleanupJob(session::identity, queue::poll,
                () -> retention.ifAvailable(service -> service.cleanup("system", false)));
    }

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    WorkerWorkspaceCleanupSchedule workerWorkspaceCleanupSchedule(WorkspaceRetentionSettings settings,
            TaskScheduler scheduler, WorkerWorkspaceCleanupJob cleanup, JobRegistry jobRegistry) {
        var job = SystemJobs.WORKSPACE_CLEANUP_QUEUE;
        var schedule = new WorkerWorkspaceCleanupSchedule(settings::getWorkspaceCleanupCron, scheduler,
                JobRegistry.monitor(job, cleanup::scheduled));
        jobRegistry.track(job, () -> {
            String cron = schedule.effectiveSchedule();
            return cron == null ? null : Timing.cron(cron, scheduler.getClock().getZone());
        }, schedule::stop);
        return schedule;
    }

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.cleanup-enabled", havingValue = "true", matchIfMissing = true)
    WorkerWorkspaceCleanupExecutor workerWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, WorkerProcessResources processes,
            CatalogMirrorAccess mirror, JdbcTemplate jdbc, PlatformTransactionManager transactions,
            OpenCodeSessionCleanup sessions) {
        return new WorkerWorkspaceCleanupExecutor(queue, session, registry, processes.lease(), processes.processes(),
                mirror, processes.root(), jdbc, transactions, sessions);
    }
}
