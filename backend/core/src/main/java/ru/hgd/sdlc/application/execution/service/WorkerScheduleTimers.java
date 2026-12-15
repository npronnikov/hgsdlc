package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.dao.DataAccessException;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

public final class WorkerScheduleTimers {
    // Retain the runtime scheduler's logging category across both roles.
    private static final Logger log =
            LoggerFactory.getLogger("ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule");

    private WorkerScheduleTimers() {
    }

    public static Duration heartbeatStaleAfter(Function<String, Optional<SystemSetting>> settings) {
        return interval(settings, "runtime.worker.heartbeat-stale-after", Duration.ofSeconds(120));
    }

    public static void refreshRoutes(WorkerRouteDirectory routes) {
        try {
            routes.refresh();
        } catch (DataAccessException failure) {
            log.warn("Worker route refresh deferred because the registry could not be read ({})",
                    failure.getClass().getSimpleName());
        }
    }

    public static Duration interval(Function<String, Optional<SystemSetting>> settings, String key, Duration fallback) {
        try {
            return settings.apply(key)
                    .map(SystemSetting::getSettingValue)
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .map(DurationStyle::detectAndParse)
                    .filter(duration -> duration.toMillis() > 0)
                    .orElse(fallback);
        } catch (DataAccessException | IllegalArgumentException | ArithmeticException failure) {
            log.warn("Using default duration for {} ({})", key, failure.getClass().getSimpleName());
            return fallback;
        }
    }
}
