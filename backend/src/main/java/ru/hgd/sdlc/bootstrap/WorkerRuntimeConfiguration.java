package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotOwnerRecovery;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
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
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.WorkerProcessResources;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.net.URI;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;


@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, WorkerRuntimeConfiguration.RuntimeRole.class})
@Import(OwnedRunStopService.class)
class WorkerRuntimeConfiguration {
    @Value("${runtime.external-gate.dispatch-interval-ms:5000}")
    private String externalGateDispatchInterval = "5000";

    @Value("${runtime.external-gate.poll-interval-ms:5000}")
    private String externalGatePollInterval = "5000";

    @Bean
    WorkerRegistrationSession workerRegistrationSession(WorkerProcessResources resources,
            @Value("${hgsdlc.worker.endpoint:}") URI configuredEndpoint,
            @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile,
            WorkerRegistryRepository registry, Environment environment) {
        URI endpoint = configuredEndpoint;
        if (endpoint == null || endpoint.toString().isEmpty()) {
            if (ApplicationRole.read(environment) != ApplicationRole.STANDALONE) {
                throw new IllegalStateException("Set hgsdlc.worker.endpoint for the worker role");
            }
            endpoint = environment.getRequiredProperty("hgsdlc.worker.standalone-endpoint", URI.class);
        }
        return new WorkerRegistrationSession(resources.processes().identity(), endpoint, resources.root().toString(),
                executionProfile, registry, () -> 0,
                () -> resources.lease().verifyMountedVolume() && !resources.processes().isQuarantined(),
                resources.processes()::previousWritersGone, resources.lease().workspaceBindingId());
    }

    @Bean
    WorkerRuntimeLifecycle workerRuntimeLifecycle(WorkerRegistrationSession session, WorkerRunProcesses processes,
            OwnedRunStartupRecovery recovery, WorkerRegistryRepository registry, SystemSettingStore settings,
            WorkerSettingsApplier applier, WorkerShutdownWork shutdownWork) {
        return new WorkerRuntimeLifecycle(session, processes, recovery, registry, new WorkerExecutionSettings(settings),
                applier, shutdownWork);
    }

    @Bean
    WorkerShutdownWork workerShutdownWork(RunWorkerQueueRepository queue, OwnedRunStopService stops,
            OwnedRunDispatcher dispatcher, OwnedBenchmarkShutdownRepository benchmarks, WorkerRunProcesses processes,
            AcpProcessLifecyclePort acp, WorkerRegistryRepository registry, PlatformTransactionManager transactions) {
        return new WorkerShutdownWork(queue, stops, dispatcher, benchmarks, processes, acp, registry, transactions);
    }

    @Bean
    WorkerSettingsApplier workerSettingsApplier(ExecutionSettingsRevisions revisions, WorkerRegistrationSession session,
            WorkerRegistryRepository registry, ApplicationEventPublisher listeners, ObjectMapper mapper) {
        return new WorkerSettingsApplier(revisions, session, registry, listeners, mapper);
    }

    @Bean
    WorkerControlExecutor workerControlExecutor() {
        return new WorkerControlExecutor(new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(100), Thread.ofPlatform().name("owned-run-control-", 0).factory()));
    }

    @Bean
    OwnedRunDispatcher ownedRunDispatcher(WorkerRegistrationSession session, RunWorkerQueueRepository queue,
            @Qualifier("applicationTaskExecutor") Executor executor, WorkerRunProcesses processes,
            OwnedRunWorkspacePreparation workspace, RunStepService steps, OwnedAcpAttemptStart acpStart,
            OwnedAcpClarification clarification, RunPublishService publish, AcpProcessLifecyclePort acp,
            OwnedRunStopService stops, WorkerControlExecutor controls, RunActivityRegistry activities,
            ObjectProvider<OwnedExternalGateWorker> externalGates) {
        var stop = new OwnedRunStopHandler(controls.executor(), processes, acp, stops,
                WorkerRuntimeLifecycle.PROCESS_STOP_TIMEOUT,
                work -> queue.findOwnedRun(session.identity(), work.runId())
                        .filter(current -> current.status() == RunStatus.STOPPING && current.fence().equals(work)).isPresent());
        return new OwnedRunDispatcher(session.identity(), queue, session::acceptsWork, executor, next -> {
            switch (next.stage()) {
                case CREATED -> workspace.prepare(next.fence());
                case QUEUED -> steps.processOwnedExecutionStep(next.fence(), acpStart, clarification);
                case WAITING_PUBLISH -> publish.publishOwned(next.fence());
                case WAITING_EXTERNAL_GATE -> externalGates.getObject().process(next.fence());
                case STOPPING -> throw new IllegalStateException("Stop must use the control executor");
            }
        }, stop, activities, steps::continuesOwnedAiSection);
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
        return new FailureSnapshotOwnerRecovery(session, new WorkerExecutionSettings(settings)::revision,
                operations, queue, activities, snapshots);
    }

    @Bean
    ScheduledTaskRegistrar ownedWorkerTimers(SystemSettingStore settings, WorkerRegistryRepository registry,
            WorkerRegistrationSession session, OwnedRunDispatcher dispatcher, WorkerRouteDirectory routes,
            FailureSnapshotOwnerRecovery snapshots, WorkerRuntimeLifecycle lifecycle) {
        var tasks = new OwnedWorkerTimers();
        var schedule = new WorkerRuntimeSchedule(settings, registry, routes);
        schedule.registerWorkerTasks(tasks, session, dispatcher);
        tasks.addFixedDelayTask(lifecycle::pollOperatorShutdown, Duration.ofSeconds(1));
        Duration dispatchDelay = DurationStyle.detectAndParse(externalGateDispatchInterval, ChronoUnit.MILLIS);
        Duration pollDelay = DurationStyle.detectAndParse(externalGatePollInterval, ChronoUnit.MILLIS);
        schedule.registerExternalGateTasks(tasks, dispatcher, dispatchDelay.compareTo(pollDelay) <= 0
                ? dispatchDelay : pollDelay);
        schedule.registerFailureSnapshotRecovery(tasks, snapshots::recover);
        schedule.registerRouteRefresh(tasks);
        return tasks;
    }

    @Bean
    WorkerSettingsPolling workerSettingsPolling(WorkerRuntimeLifecycle lifecycle, SystemSettingStore settings,
            @Value("${hgsdlc.worker.settings-poll-interval:60s}") String pollInterval) {
        return new WorkerSettingsPolling(lifecycle::refreshSettings, settings, pollInterval);
    }

    static final class RuntimeRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return ApplicationRole.read(context.getEnvironment()) != ApplicationRole.API;
        }
    }

    record WorkerControlExecutor(ExecutorService executor) implements AutoCloseable {
        @Override
        public void close() {
            executor.shutdownNow();
        }
    }

    private static final class OwnedWorkerTimers extends ScheduledTaskRegistrar {
        private final ExecutorService timers;

        private OwnedWorkerTimers() {
            var scheduler = Executors.newScheduledThreadPool(4, Thread.ofPlatform().name("owned-worker-timer-", 0).factory());
            timers = scheduler;
            setScheduler(scheduler);
        }

        @Override
        public void destroy() {
            super.destroy();
            timers.shutdownNow();
        }
    }
}
