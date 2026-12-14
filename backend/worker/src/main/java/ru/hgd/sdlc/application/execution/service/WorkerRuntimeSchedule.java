package ru.hgd.sdlc.application.execution.service;

import org.springframework.scheduling.config.ContextLifecycleScheduledTaskRegistrar;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers.Interval;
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
    private final WorkerScheduleTimers timers;

    public WorkerRuntimeSchedule(Function<String, Optional<SystemSetting>> settings, WorkerRegistryRepository registry,
            WorkerRouteDirectory routes) {
        this.settings = settings;
        this.timers = new WorkerScheduleTimers(settings);
        this.registry = registry;
        this.routes = routes;
    }

    public ScheduledTaskRegistrar createTasks(WorkerRegistrationSession session, OwnedRunDispatcher dispatcher,
            Runnable pollOperatorShutdown, Runnable recoverFailureSnapshots, Duration externalGateDelay) {
        var tasks = new OwnedWorkerTimers();
        tasks.addTriggerTask(session::heartbeat, timers.delayAfterCompletion(Interval.HEARTBEAT));
        tasks.addTriggerTask(() -> dispatcher.poll(PAGE_SIZE), timers.delayAfterCompletion(Interval.QUEUE_POLL));
        tasks.addTriggerTask(this::sweepStaleHeartbeats, timers.delayAfterCompletion(Interval.HEARTBEAT));
        tasks.addFixedDelayTask(pollOperatorShutdown, Duration.ofSeconds(1));
        tasks.addFixedDelayTask(() -> dispatcher.pollExternalGates(PAGE_SIZE), externalGateDelay);
        tasks.addTriggerTask(recoverFailureSnapshots, timers.delayAfterCompletion(Interval.QUEUE_POLL));
        timers.registerRouteRefresh(tasks, routes);
        return tasks;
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
