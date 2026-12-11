package ru.hgd.sdlc.application.execution.service;

import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers.Interval;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.time.Duration;

public class WorkerRuntimeSchedule {
    private static final int PAGE_SIZE = 100;

    private final SystemSettingStore settings;
    private final WorkerRegistryRepository registry;
    private final WorkerRouteDirectory routes;
    private final WorkerScheduleTimers timers;

    public WorkerRuntimeSchedule(SystemSettingStore settings, WorkerRegistryRepository registry,
            WorkerRouteDirectory routes) {
        this.settings = settings;
        this.timers = new WorkerScheduleTimers(settings::findSetting);
        this.registry = registry;
        this.routes = routes;
    }

    public void registerWorkerTasks(ScheduledTaskRegistrar tasks, WorkerRegistrationSession session,
            OwnedRunDispatcher dispatcher) {
        tasks.addTriggerTask(session::heartbeat, timers.delayAfterCompletion(Interval.HEARTBEAT));
        tasks.addTriggerTask(() -> dispatcher.poll(PAGE_SIZE), timers.delayAfterCompletion(Interval.QUEUE_POLL));
        tasks.addTriggerTask(this::sweepStaleHeartbeats, timers.delayAfterCompletion(Interval.HEARTBEAT));
    }

    public void registerExternalGateTasks(ScheduledTaskRegistrar tasks, OwnedRunDispatcher dispatcher, Duration delay) {
        tasks.addFixedDelayTask(() -> dispatcher.pollExternalGates(PAGE_SIZE), delay);
    }

    public void registerFailureSnapshotRecovery(ScheduledTaskRegistrar tasks, Runnable recover) {
        tasks.addTriggerTask(recover, timers.delayAfterCompletion(Interval.QUEUE_POLL));
    }

    public static Duration heartbeatStaleAfter(SystemSettingStore settings) {
        return WorkerScheduleTimers.interval(settings::findSetting, Interval.STALE_AFTER);
    }

    public void registerRouteRefresh(ScheduledTaskRegistrar tasks) {
        timers.registerRouteRefresh(tasks, routes);
    }

    private void sweepStaleHeartbeats() {
        Duration staleAfter = heartbeatStaleAfter(settings);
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
}
