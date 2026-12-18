package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRunRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupSchedule;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import java.util.Map;

@Conditional(RuntimeRole.class)
public class WorkerSettingsConfiguration {
    @Bean
    ExecutionSettingsRevisions executionSettingsRevisions(WorkerSettingQueries settings) {
        return new ExecutionSettingsRevisions(settings);
    }

    @Bean
    AiNodeExecutionSettings aiNodeExecutionSettings(AcpProcessSettings process, AgentWorkspaceSettings workspace) {
        return new AiNodeExecutionSettings() {
            @Override
            public int getAiTimeoutSeconds() {
                return process.getAiTimeoutSeconds();
            }

            @Override
            public String getRuntimeCodingAgent() {
                return workspace.getRuntimeCodingAgent();
            }
        };
    }

    @Bean
    AcpProcessSettings acpProcessSettings(WorkerSettingQueries settings, AgentWorkspaceSettings agents) {
        var execution = new WorkerExecutionSettings(settings::findById);
        return new AcpProcessSettings() {
            @Override
            public AcpCapacityLimits getAcpCapacityLimits() {
                return AcpCapacityLimits.fromSettings(settings.findAll());
            }

            @Override
            public int getAiTimeoutSeconds() {
                return execution.aiTimeoutSeconds();
            }

            @Override
            public String getRuntimeAgentLaunchCommand(String codingAgent) {
                return agents.getRuntimeAgentLaunchCommand(codingAgent);
            }
        };
    }

    @Bean
    WorkspaceRootProvider workspaceRootProvider(WorkerRegistrationSession registration) {
        return registration::workspaceRoot;
    }

    @Bean
    WorkerShutdownWork workerShutdownWork(RunWorkerQueueRepository queue, OwnedRunStopService stops,
            OwnedRunDispatcher dispatcher, OwnedBenchmarkShutdownRepository benchmarks, WorkerRunProcesses processes,
            AcpProcessLifecyclePort acp, WorkerRegistryRepository registry, PlatformTransactionManager transactions) {
        return new WorkerShutdownWork(queue, stops, dispatcher, benchmarks, processes, acp, registry, transactions);
    }

    @Bean
    WorkerRuntimeLifecycle workerRuntimeLifecycle(WorkerRegistrationSession session, WorkerRunProcesses processes,
            WorkerRunRecovery recovery, WorkerRegistryRepository registry, WorkerSettingQueries settings,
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
    WorkerSettingsPolling workerSettingsPolling(WorkerRuntimeLifecycle lifecycle,
            ObjectProvider<ServerMetricSamplerJob> metrics, ObjectProvider<WorkerWorkspaceCleanupSchedule> cleanup) {
        return new WorkerSettingsPolling(lifecycle::refreshSettings, Map.of(
                SystemJobs.SERVER_METRIC_SAMPLE.name(), () -> metrics.ifAvailable(ServerMetricSamplerJob::reschedule),
                SystemJobs.WORKSPACE_CLEANUP_QUEUE.name(), () -> cleanup.ifAvailable(WorkerWorkspaceCleanupSchedule::reschedule)));
    }
}
