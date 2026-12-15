package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRunRecovery;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import java.util.Map;

@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
public class WorkerSettingsConfiguration {
    @Bean
    WorkerShutdownWork workerShutdownWork(RunWorkerQueueRepository queue, OwnedRunStopService stops,
            OwnedRunDispatcher dispatcher, OwnedBenchmarkShutdownRepository benchmarks, WorkerRunProcesses processes,
            AcpProcessLifecyclePort acp, WorkerRegistryRepository registry, PlatformTransactionManager transactions) {
        return new WorkerShutdownWork(queue, stops, dispatcher, benchmarks, processes, acp, registry, transactions);
    }

    @Bean
    WorkerRuntimeLifecycle workerRuntimeLifecycle(WorkerRegistrationSession session, WorkerRunProcesses processes,
            WorkerRunRecovery recovery, WorkerRegistryRepository registry, SettingsRepository settings,
            WorkerSettingsApplier applier, WorkerShutdownWork shutdownWork) {
        return new WorkerRuntimeLifecycle(session, processes, recovery, registry,
                new WorkerExecutionSettings(settings::findById)::revision, applier::refresh, shutdownWork);
    }

    @Bean
    WorkerSettingsApplier workerSettingsApplier(ExecutionSettingsSnapshotReader revisions,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, ApplicationEventPublisher listeners) {
        return new WorkerSettingsApplier(revisions, session, registry, listeners);
    }

    @Bean
    WorkerSettingsPolling workerSettingsPolling(WorkerRuntimeLifecycle lifecycle, SettingsRepository settings,
            @Value(SystemJobs.WORKER_SETTINGS_DEFAULT) String pollInterval, JobRegistry jobRegistry,
            ObjectProvider<RunWorkspaceCleanupJob> workspaceCleanup, ObjectProvider<ServerMetricSamplerJob> metrics) {
        var polling = new WorkerSettingsPolling(lifecycle::refreshSettings, settings, pollInterval, Map.of(
                SystemJobs.RUN_WORKSPACE_RETENTION.name(), () -> workspaceCleanup.ifAvailable(RunWorkspaceCleanupJob::reschedule),
                SystemJobs.SERVER_METRIC_SAMPLE.name(), () -> metrics.ifAvailable(ServerMetricSamplerJob::reschedule)));
        jobRegistry.track(SystemJobs.WORKER_SETTINGS_POLL, polling::effectiveSchedule);
        return polling;
    }
}
