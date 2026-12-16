package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRecoveryPort;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotOwnerRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class WorkerRuntimeTimersConfiguration {
    @Bean
    AcpProcessSweeper acpProcessSweeper(AcpProcessManager processManager, SystemSettingStore settings) {
        return new AcpProcessSweeper(processManager, settings::getAcpGateIdleTimeoutSeconds);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry, SettingsRepository settings) {
        return new WorkerRouteDirectory(registry, settings);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    FailureSnapshotOwnerRecovery failureSnapshotOwnerRecovery(WorkerRegistrationSession session,
            SettingsRepository settings, FailureSnapshotRepository operations, RunWorkerQueueRepository queue,
            RunActivityRegistry activities, FailureSnapshotRecoveryPort snapshots) {
        return new FailureSnapshotOwnerRecovery(session, new WorkerExecutionSettings(settings::findById)::revision,
                operations, queue, activities, snapshots);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    ScheduledTaskRegistrar ownedWorkerTimers(SettingsRepository settings,
            WorkerRegistrationSession session, OwnedRunDispatcher dispatcher,
            FailureSnapshotOwnerRecovery snapshots, WorkerRuntimeLifecycle lifecycle, JobRegistry jobs) {
        return new WorkerRuntimeSchedule(settings::findById, jobs).createTasks(session, dispatcher,
                lifecycle::pollOperatorShutdown, snapshots::recover);
    }
}
