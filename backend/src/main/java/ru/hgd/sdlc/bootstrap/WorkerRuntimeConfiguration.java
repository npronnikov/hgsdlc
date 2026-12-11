package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotOwnerRecovery;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatchStages;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;

import java.time.Duration;
import java.time.temporal.ChronoUnit;


@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
@Import({OwnedRunStopService.class, WorkerSettingsConfiguration.class, WorkerOwnedDispatchConfiguration.class})
class WorkerRuntimeConfiguration {
    @Value("${runtime.external-gate.dispatch-interval-ms:5000}")
    private String externalGateDispatchInterval = "5000";

    @Value("${runtime.external-gate.poll-interval-ms:5000}")
    private String externalGatePollInterval = "5000";

    @Bean
    OwnedRunDispatchStages ownedRunDispatchStages(OwnedRunWorkspacePreparation workspace, RunStepService steps,
            OwnedAcpAttemptStart acpStart, OwnedAcpClarification clarification, RunPublishService publish,
            ObjectProvider<OwnedExternalGateWorker> externalGates) {
        return new OwnedRunDispatchStages() {
            @Override
            public void advance(DispatchableRun next) {
                switch (next.stage()) {
                    case CREATED -> workspace.prepare(next.fence());
                    case QUEUED -> steps.processOwnedExecutionStep(next.fence(), acpStart, clarification);
                    case WAITING_PUBLISH -> publish.publishOwned(next.fence());
                    case WAITING_EXTERNAL_GATE -> externalGates.getObject().process(next.fence());
                    case STOPPING -> throw new IllegalStateException("Stop must use the control executor");
                }
            }

            @Override
            public boolean continuesOwnedAiSection(RunWork previous, RunWork next) {
                return steps.continuesOwnedAiSection(previous, next);
            }
        };
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    RunWorkerAdapter localOwnedRunWakeAdapter(ObjectProvider<OwnedRunDispatcher> dispatchers) {
        return runId -> dispatchers.getObject().wake(runId);
    }

    @Bean
    WorkerRouteDirectory workerRouteDirectory(WorkerRegistryRepository registry) {
        return new WorkerRouteDirectory(registry);
    }

    @Bean
    FailureSnapshotOwnerRecovery failureSnapshotOwnerRecovery(WorkerRegistrationSession session,
            SystemSettingStore settings, FailureSnapshotRepository operations, RunWorkerQueueRepository queue,
            RunActivityRegistry activities, FailureSnapshotService snapshots) {
        return new FailureSnapshotOwnerRecovery(session, new WorkerExecutionSettings(settings::findSetting)::revision,
                operations, queue, activities, snapshots);
    }

    @Bean
    ScheduledTaskRegistrar ownedWorkerTimers(SystemSettingStore settings, WorkerRegistryRepository registry,
            WorkerRegistrationSession session, OwnedRunDispatcher dispatcher, WorkerRouteDirectory routes,
            FailureSnapshotOwnerRecovery snapshots, WorkerRuntimeLifecycle lifecycle) {
        Duration dispatchDelay = DurationStyle.detectAndParse(externalGateDispatchInterval, ChronoUnit.MILLIS);
        Duration pollDelay = DurationStyle.detectAndParse(externalGatePollInterval, ChronoUnit.MILLIS);
        return new WorkerRuntimeSchedule(settings::findSetting, registry, routes).createTasks(session, dispatcher,
                lifecycle::pollOperatorShutdown, snapshots::recover, dispatchDelay.compareTo(pollDelay) <= 0
                        ? dispatchDelay : pollDelay);
    }
}
