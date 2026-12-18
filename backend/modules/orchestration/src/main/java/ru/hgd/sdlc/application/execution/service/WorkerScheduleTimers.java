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
    public static final Duration DEFAULT_HEARTBEAT_STALE_AFTER = Duration.ofSeconds(120);
    static final Duration DEFAULT_ROUTE_TTL = Duration.ofSeconds(60);
    // Retain the runtime scheduler's logging category across both roles.
    private static final Logger log =
            LoggerFactory.getLogger("ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule");

    private WorkerScheduleTimers() {
    }

    public static Duration heartbeatStaleAfter(Function<String, Optional<SystemSetting>> settings) {
        return interval(settings, "runtime.worker.heartbeat-stale-after", DEFAULT_HEARTBEAT_STALE_AFTER);
    }

    static Duration routeTtl(Function<String, Optional<SystemSetting>> settings) {
        return interval(settings, "runtime.worker.registry-refresh-interval", DEFAULT_ROUTE_TTL);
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
