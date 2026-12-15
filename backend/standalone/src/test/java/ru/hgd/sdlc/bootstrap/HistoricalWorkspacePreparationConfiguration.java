package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.scheduling.TaskScheduler;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedExternalGateAction;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.PreviousSchema.class, RuntimeRole.class})
class HistoricalWorkspacePreparationConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    OwnedExternalGateAction ownedExternalGateAction(ObjectProvider<OwnedExternalGateWorker> gates) {
        return work -> gates.getObject().process(work);
    }
    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    OwnedRunWorkspacePreparation ownedRunWorkspacePreparation(RunWorkerQueueRepository queue,
            ExecutionRunRepository runs, OwnedRunCreationRepository inputs, RunUserFilePreparation filePreparation,
            RunUserFileService files, RunWorkspacePaths paths, RunWorkspaceBootstrap bootstrap,
            OwnedRunWorkspaceTxService state, RunWorkspaceCleanupService cleanup) {
        return new OwnedRunWorkspacePreparation(queue, runs, inputs, filePreparation, files, paths, bootstrap, state,
                () -> cleanup.cleanupWorkspacesIfLowDisk("prelaunch"));
    }

    @Bean
    @Conditional(LegacyStandalone.class)
    RunWorkspaceCleanupJob runWorkspaceCleanupJob(RunWorkspaceCleanupService cleanup,
            SystemSettingStore settings, TaskScheduler taskScheduler, JobRegistry jobRegistry) {
        var job = new RunWorkspaceCleanupJob(() -> cleanup.cleanupWorkspaces(new CleanupWorkspacesCommand("system")),
                settings::getWorkspaceCleanupCron, taskScheduler);
        jobRegistry.track(SystemJobs.RUN_WORKSPACE_RETENTION, job::effectiveSchedule, job::stop);
        return job;
    }

    static final class LegacyStandalone implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return ApplicationRole.read(environment) == ApplicationRole.STANDALONE
                    && !WorkerExecutionMode.from(environment).managed();
        }
    }
}
