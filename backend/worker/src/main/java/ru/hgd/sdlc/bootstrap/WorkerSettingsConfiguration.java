package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRunRecovery;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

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
            WorkerRegistrationSession session, WorkerRegistryRepository registry, ApplicationEventPublisher listeners,
            ObjectMapper mapper) {
        return new WorkerSettingsApplier(revisions, session, registry, listeners, mapper);
    }

    @Bean
    WorkerSettingsPolling workerSettingsPolling(WorkerRuntimeLifecycle lifecycle, SettingsRepository settings,
            @Value("${hgsdlc.worker.settings-poll-interval:60s}") String pollInterval) {
        return new WorkerSettingsPolling(lifecycle::refreshSettings, settings, pollInterval);
    }
}
