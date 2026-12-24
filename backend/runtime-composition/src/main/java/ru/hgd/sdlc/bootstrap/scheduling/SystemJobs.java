package ru.hgd.sdlc.bootstrap.scheduling;

import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.time.Duration;

/** Расписания системных задач. Для fixed delay пауза отсчитывается от завершения предыдущего вызова. */
public final class SystemJobs {
    private static final String SPRING = "taskScheduler";
    public static final String WORKER_TIMERS = "owned-worker-timer";

    // Повторяет отложенную очистку ресурсов процессов ACP. Раз в минуту, первый вызов через минуту.
    public static final FixedDelay ACP_DEFERRED_CLEANUP = springDelay("acp-deferred-cleanup", "60000", "60000");

    // Удаляет временные каталоги прерванных проверок MCP при запуске и затем каждый час.
    public static final FixedDelay MCP_DIAGNOSTIC_CLEANUP = springDelay("mcp-diagnostic-cleanup", "1h", "0");

    // Разбирает очередь полного удаления workspace. Первый вызов сразу, затем каждые 120 с.
    public static final FixedDelay WORKSPACE_CLEANUP_QUEUE = springDelay("workspace-cleanup-queue", "120000", "0");

    // Записывает загрузку CPU и память. Первый замер сразу, затем по умолчанию каждые 30 с по fixed rate из БД.
    public static final Job SERVER_METRIC_SAMPLE = new Job("server-metric-sample", SPRING,
            "database fixed rate " + SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY);

    public static final RuntimeInterval HEARTBEAT_INTERVAL = runtimeInterval("heartbeat-interval", 60);
    public static final RuntimeInterval QUEUE_INTERVAL = runtimeInterval("queue-poll-interval", 30);

    // Обновляет отметку активности worker и запускает асинхронную сверку настроек.
    // Первый вызов сразу, затем по умолчанию раз в минуту, интервал из БД.
    public static final Job WORKER_HEARTBEAT = runtimeJob("worker-heartbeat", HEARTBEAT_INTERVAL);

    // Проверяет остановку worker, подбирает его Run и фоновые запросы каталога моделей.
    // Первый вызов сразу, затем по умолчанию раз в 30 с, интервал из БД.
    public static final Job WORKER_RUN_QUEUE = runtimeJob("worker-run-queue", QUEUE_INTERVAL);

    private SystemJobs() {
    }

    private static FixedDelay springDelay(String name, String interval, String initialDelay) {
        return new FixedDelay(new Job(name, SPRING, interval + " / " + initialDelay), interval, initialDelay);
    }

    private static Job runtimeJob(String name, RuntimeInterval interval) {
        return new Job(name, WORKER_TIMERS, "database fixed delay " + interval.key());
    }

    private static RuntimeInterval runtimeInterval(String key, long seconds) {
        return new RuntimeInterval("runtime.worker." + key, Duration.ofSeconds(seconds));
    }

    public record Job(String name, String executor, String scheduleSource) {
        public Job onExecutor(String executor) {
            return new Job(name, executor, scheduleSource);
        }
    }

    public record FixedDelay(Job job, String interval, String initialDelay) {
        Duration resolveInterval(Environment environment) {
            Duration resolved = parseDuration(environment.resolveRequiredPlaceholders(interval));
            if (resolved.isZero() || resolved.isNegative()) {
                throw new IllegalArgumentException("Fixed delay must be positive for " + job.name());
            }
            return resolved;
        }

        Duration resolveInitialDelay(Environment environment) {
            String resolved = environment.resolveRequiredPlaceholders(initialDelay);
            Duration value = resolved.isBlank() ? Duration.ZERO : parseDuration(resolved);
            return value.isNegative() ? Duration.ZERO : value;
        }
    }

    public record RuntimeInterval(String key, Duration fallback) {
    }

    public static Duration parseDuration(String value) {
        return SchedulerTimingDefaults.parseDuration(value);
    }
}
