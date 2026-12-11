package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

public final class WorkerScheduleTimers {
    // Retain the runtime scheduler's logging category across both roles.
    private static final Logger log =
            LoggerFactory.getLogger("ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule");

    enum Interval {
        HEARTBEAT("heartbeat-interval", 60),
        QUEUE_POLL("queue-poll-interval", 30),
        STALE_AFTER("heartbeat-stale-after", 120),
        ROUTE_REFRESH("registry-refresh-interval", 60);

        private final String key;
        private final Duration fallback;

        Interval(String key, long seconds) {
            this.key = "runtime.worker." + key;
            this.fallback = Duration.ofSeconds(seconds);
        }
    }

    private final Function<String, Optional<SystemSetting>> settings;

    public WorkerScheduleTimers(Function<String, Optional<SystemSetting>> settings) {
        this.settings = settings;
    }

    public static Duration heartbeatStaleAfter(Function<String, Optional<SystemSetting>> settings) {
        return interval(settings, Interval.STALE_AFTER);
    }

    public void registerRouteRefresh(ScheduledTaskRegistrar tasks, WorkerRouteDirectory routes) {
        tasks.addTriggerTask(() -> refreshRoutes(routes), delayAfterCompletion(Interval.ROUTE_REFRESH));
    }

    private static void refreshRoutes(WorkerRouteDirectory routes) {
        try {
            routes.refresh();
        } catch (DataAccessException failure) {
            log.warn("Worker route refresh deferred because the registry could not be read ({})",
                    failure.getClass().getSimpleName());
        }
    }

    Trigger delayAfterCompletion(Interval timer) {
        return context -> context.lastCompletion() == null
                ? context.getClock().instant()
                : context.lastCompletion().plus(interval(settings, timer));
    }

    static Duration interval(Function<String, Optional<SystemSetting>> settings, Interval timer) {
        try {
            return settings.apply(timer.key)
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
