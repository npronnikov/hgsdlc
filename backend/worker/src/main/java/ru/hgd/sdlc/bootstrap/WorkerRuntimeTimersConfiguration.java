package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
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
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class WorkerRuntimeTimersConfiguration {
    @Value(SystemJobs.EXTERNAL_GATE_DISPATCH_INTERVAL)
    private String externalGateDispatchInterval = SystemJobs.EXTERNAL_GATE_DEFAULT_MS;

    @Value(SystemJobs.EXTERNAL_GATE_POLL_INTERVAL)
    private String externalGatePollInterval = SystemJobs.EXTERNAL_GATE_DEFAULT_MS;

    @Bean
    AcpProcessSweeper acpProcessSweeper(AcpProcessManager processManager, SystemSettingStore settings) {
        return new AcpProcessSweeper(processManager, settings::getAcpGateIdleTimeoutSeconds);
    }

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry) {
        return new WorkerRouteDirectory(registry);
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
    ScheduledTaskRegistrar ownedWorkerTimers(SettingsRepository settings, WorkerRegistryRepository registry,
            WorkerRegistrationSession session, OwnedRunDispatcher dispatcher, WorkerRouteDirectory routes,
            FailureSnapshotOwnerRecovery snapshots, WorkerRuntimeLifecycle lifecycle, JobRegistry jobs) {
        Duration dispatchDelay = SystemJobs.parseDuration(externalGateDispatchInterval);
        Duration pollDelay = SystemJobs.parseDuration(externalGatePollInterval);
        return new WorkerRuntimeSchedule(settings::findById, registry, routes, jobs).createTasks(session, dispatcher,
                lifecycle::pollOperatorShutdown, snapshots::recover, dispatchDelay.compareTo(pollDelay) <= 0
                        ? dispatchDelay : pollDelay);
    }
}
