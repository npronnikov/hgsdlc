package ru.hgd.sdlc.bootstrap;

import org.springframework.scheduling.config.ContextLifecycleScheduledTaskRegistrar;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public final class WorkerRuntimeSchedule {
    private static final int PAGE_SIZE = 100;

    private final Function<String, Optional<SystemSetting>> settings;
    private final WorkerRegistryRepository registry;
    private final WorkerRouteDirectory routes;
    private final JobRegistry jobs;

    public WorkerRuntimeSchedule(Function<String, Optional<SystemSetting>> settings, WorkerRegistryRepository registry,
            WorkerRouteDirectory routes, JobRegistry jobs) {
        this.settings = settings;
        this.jobs = jobs;
        this.registry = registry;
        this.routes = routes;
    }

    public ScheduledTaskRegistrar createTasks(WorkerRegistrationSession session, OwnedRunDispatcher dispatcher,
            Runnable pollOperatorShutdown, Runnable recoverFailureSnapshots, Duration externalGateDelay) {
        var tasks = new OwnedWorkerTimers();
        jobs.completionDelay(tasks, SystemJobs.WORKER_HEARTBEAT, () -> interval(SystemJobs.HEARTBEAT_INTERVAL),
                session::heartbeat);
        jobs.completionDelay(tasks, SystemJobs.WORKER_RUN_QUEUE, () -> interval(SystemJobs.QUEUE_INTERVAL),
                () -> dispatcher.poll(PAGE_SIZE));
        jobs.completionDelay(tasks, SystemJobs.WORKER_STALE_HEARTBEAT_SWEEP, () -> interval(SystemJobs.HEARTBEAT_INTERVAL),
                this::sweepStaleHeartbeats);
        jobs.fixedDelay(tasks, SystemJobs.WORKER_OPERATOR_SHUTDOWN, SystemJobs.OPERATOR_SHUTDOWN_INTERVAL,
                pollOperatorShutdown);
        jobs.fixedDelay(tasks, SystemJobs.WORKER_EXTERNAL_GATE_QUEUE, externalGateDelay,
                () -> dispatcher.pollExternalGates(PAGE_SIZE));
        jobs.completionDelay(tasks, SystemJobs.WORKER_FAILURE_SNAPSHOT_RECOVERY, () -> interval(SystemJobs.QUEUE_INTERVAL),
                recoverFailureSnapshots);
        jobs.completionDelay(tasks, SystemJobs.WORKER_ROUTE_REFRESH, () -> interval(SystemJobs.ROUTE_INTERVAL),
                () -> WorkerScheduleTimers.refreshRoutes(routes));
        return tasks;
    }

    private Duration interval(SystemJobs.RuntimeInterval definition) {
        return WorkerScheduleTimers.interval(settings, definition.key(), definition.fallback());
    }

    private void sweepStaleHeartbeats() {
        Duration staleAfter = WorkerScheduleTimers.heartbeatStaleAfter(settings);
        String cursor = null;
        while (true) {
            var stale = registry.findStaleHeartbeats(staleAfter, cursor, PAGE_SIZE);
            stale.forEach(heartbeat -> registry.markStale(heartbeat.identity(), heartbeat.observedAt(), staleAfter));
            if (stale.size() < PAGE_SIZE) {
                return;
            }
            cursor = stale.getLast().identity().workerId();
        }
    }

    private static final class OwnedWorkerTimers extends ContextLifecycleScheduledTaskRegistrar {
        private final ExecutorService timers;

        private OwnedWorkerTimers() {
            var scheduler = Executors.newScheduledThreadPool(4, Thread.ofPlatform().name(SystemJobs.WORKER_TIMERS + "-", 0).factory());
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
