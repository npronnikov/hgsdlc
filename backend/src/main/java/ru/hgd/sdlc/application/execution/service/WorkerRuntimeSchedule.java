package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;

public class WorkerRuntimeSchedule {
    private static final Logger log = LoggerFactory.getLogger(WorkerRuntimeSchedule.class);
    private static final int PAGE_SIZE = 100;

    private enum Interval {
        HEARTBEAT("heartbeat-interval", 60),
        QUEUE_POLL("queue-poll-interval", 30),
        STALE_AFTER("heartbeat-stale-after", 120),
        SETTINGS_POLL("settings-poll-interval", 60),
        ROUTE_REFRESH("registry-refresh-interval", 60);

        private final String key;
        private final Duration fallback;

        Interval(String key, long seconds) {
            this.key = "runtime.worker." + key;
            this.fallback = Duration.ofSeconds(seconds);
        }
    }

    private final SystemSettingStore settings;
    private final WorkerRegistryRepository registry;
    private final WorkerRouteDirectory routes;

    public WorkerRuntimeSchedule(SystemSettingStore settings, WorkerRegistryRepository registry,
            WorkerRouteDirectory routes) {
        this.settings = settings;
        this.registry = registry;
        this.routes = routes;
    }

    public void registerWorkerTasks(ScheduledTaskRegistrar tasks, WorkerRegistrationSession session,
            OwnedRunDispatcher dispatcher) {
        registerWorkerTasks(tasks, session, dispatcher, null);
    }

    public void registerWorkerTasks(ScheduledTaskRegistrar tasks, WorkerRegistrationSession session,
            OwnedRunDispatcher dispatcher, Runnable checkReadiness) {
        tasks.addTriggerTask(session::heartbeat, delayAfterCompletion(Interval.HEARTBEAT));
        tasks.addTriggerTask(() -> dispatcher.poll(PAGE_SIZE), delayAfterCompletion(Interval.QUEUE_POLL));
        tasks.addTriggerTask(this::sweepStaleHeartbeats, delayAfterCompletion(Interval.HEARTBEAT));
        if (checkReadiness != null) {
            tasks.addTriggerTask(checkReadiness, delayAfterCompletion(Interval.SETTINGS_POLL));
        }
    }

    public void registerFailureSnapshotRecovery(ScheduledTaskRegistrar tasks, Runnable recover) {
        tasks.addTriggerTask(recover, delayAfterCompletion(Interval.QUEUE_POLL));
    }

    public static Duration heartbeatStaleAfter(SystemSettingStore settings) {
        return interval(settings, Interval.STALE_AFTER);
    }

    public void registerRouteRefresh(ScheduledTaskRegistrar tasks) {
        tasks.addTriggerTask(this::refreshRoutes, delayAfterCompletion(Interval.ROUTE_REFRESH));
    }

    private void refreshRoutes() {
        try {
            routes.refresh();
        } catch (DataAccessException failure) {
            log.warn("Worker route refresh deferred because the registry could not be read ({})",
                    failure.getClass().getSimpleName());
        }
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

    private Trigger delayAfterCompletion(Interval timer) {
        return context -> context.lastCompletion() == null
                ? context.getClock().instant()
                : context.lastCompletion().plus(interval(settings, timer));
    }

    private static Duration interval(SystemSettingStore settings, Interval timer) {
        try {
            return settings.findSetting(timer.key)
                    .map(SystemSetting::getSettingValue)
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .map(DurationStyle::detectAndParse)
                    .filter(duration -> duration.toMillis() > 0)
                    .orElse(timer.fallback);
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException failure) {
            log.warn("Using default duration for {} ({})", timer.key, failure.getClass().getSimpleName());
            return timer.fallback;
        }
    }
}
