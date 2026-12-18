package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** Расписания системных задач. Для fixed delay пауза отсчитывается от завершения предыдущего вызова. */
public final class SystemJobs {
    private static final String SPRING = "taskScheduler";
    public static final String WORKER_TIMERS = "owned-worker-timer";

    // Закрывает чаты с завершённой сессией входа или истёкшим сроком хранения. Каждый час в HH:11 по зоне планировщика.
    public static final Cron ASSISTANT_CHAT_EXPIRY = new Cron("assistant-chat-expiry", "0 11 * * * *");

    // Удаляет из журнала действий строки с истёкшим сроком хранения и приводит его к квоте. По умолчанию
    // ежедневно в 03:17 по зоне планировщика; расписание задаётся audit.user-activity.cleanup-cron.
    public static final Cron USER_ACTIVITY_CLEANUP = new Cron("user-activity-cleanup",
            "${audit.user-activity.cleanup-cron:0 17 3 * * *}");

    // Записывает в журнал действий сессии входа с истёкшим сроком, даже если с таким токеном больше не пришли.
    // По умолчанию раз в минуту, первый вызов через минуту.
    public static final FixedDelay SESSION_EXPIRY_SWEEP = springDelay("session-expiry-sweep",
            "${audit.user-activity.session-expiry-sweep-interval-ms:60000}",
            "${audit.user-activity.session-expiry-sweep-initial-delay-ms:60000}");

    // Сверяет цепочку строк журнала с их содержимым; нарушенная строка или разрыв — событием журнала
    // о самом себе. По умолчанию ежедневно в 03:47 по зоне планировщика; расписание задаётся
    // audit.user-activity.integrity-cron.
    public static final Cron USER_ACTIVITY_INTEGRITY_CHECK = new Cron("user-activity-integrity-check",
            "${audit.user-activity.integrity-cron:0 47 3 * * *}");

    // Лидер проверяет календарь и создаёт Run для наступивших окон. По умолчанию раз в 30 с, первый вызов через 10 с.
    public static final FixedDelay RUN_SCHEDULE_DISPATCH = springDelay("run-schedule-dispatch",
            "${runtime.scheduler.run-schedules.dispatch-interval-ms:${runtime.schedule.dispatch-interval-ms:30000}}",
            "${runtime.scheduler.run-schedules.dispatch-initial-delay-ms:${runtime.schedule.dispatch-initial-delay-ms:10000}}");

    // Сверяет PR для ожидающих Run и публикаций каталога. По умолчанию раз в 30 с, первый вызов через 20 с.
    public static final FixedDelay PR_QUEUE = springDelay("pr-queue",
            "${runtime.pr-queue.interval-ms:${runtime.pr-state-poll-interval-ms:30000}}",
            "${runtime.pr-queue.initial-delay-ms:${runtime.pr-state-poll-initial-delay-ms:20000}}");

    // Готовит и сверяет Run-кандидаты benchmark, обрабатывает их ожидающие Gate. Раз в минуту, впервые через 15 с по умолчанию.
    public static final FixedDelay BENCHMARK_DISPATCH = springDelay("benchmark-dispatch",
            "${benchmark.dispatch-interval-ms:60000}", "${benchmark.dispatch-initial-delay-ms:15000}");

    // Собирает материалы для сравнения исходного Run и кандидата. По умолчанию раз в 30 с, впервые через 18 с.
    public static final FixedDelay BENCHMARK_EVIDENCE = springDelay("benchmark-evidence",
            "${benchmark.evidence-interval-ms:30000}", "${benchmark.evidence-initial-delay-ms:18000}");

    // Передаёт кейсы benchmark на оценку и публикует готовые отчёты. Раз в 30 с, впервые через 22 с по умолчанию.
    public static final FixedDelay BENCHMARK_JUDGE = springDelay("benchmark-judge",
            "${benchmark.judge-interval-ms:30000}", "${benchmark.judge-initial-delay-ms:22000}");

    // Убирает завершившиеся или слишком долго простаивающие процессы ACP. Сразу при запуске таймера, затем раз в минуту.
    public static final FixedDelay ACP_PROCESS_SWEEP = springDelay("acp-process-sweep", "60000", "0");

    // Повторяет отложенную очистку ресурсов процессов ACP. Раз в минуту, первый вызов через минуту.
    public static final FixedDelay ACP_DEFERRED_CLEANUP = springDelay("acp-deferred-cleanup", "60000", "60000");

    // Закрывает простаивающие сессии ассистента и убирает оборванные соединения ACP. Сразу, затем раз в минуту.
    public static final FixedDelay ASSISTANT_ACP_SESSION_SWEEP = springDelay("assistant-acp-session-sweep", "60000", "0");

    // Разбирает очередь удаления и очищает workspace по сроку хранения. По умолчанию ежедневно в 03:00.
    public static final Job WORKSPACE_CLEANUP_QUEUE = new Job("workspace-cleanup-queue", SPRING,
            "database cron " + WorkspaceRetentionSettings.WORKSPACE_CLEANUP_CRON_KEY);

    // Лидер удаляет замеры worker старше настроенного срока хранения. Каждый день в 04:00 по зоне планировщика.
    public static final Cron WORKER_METRIC_PRUNE = new Cron("worker-metric-prune", "0 0 4 * * *");

    // Записывает загрузку CPU и память. Первый замер сразу, затем по умолчанию каждые 10 с по fixed rate из БД.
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

    public static final Job WORKER_EXTERNAL_GATE_POLL = new Job("worker-external-gate-poll", "owned-external-gate-timer",
            "fixed delay " + ExternalGateProperties.POLL_INTERVAL);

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

    public record Cron(String name, String expression) {
        Job job() {
            return new Job(name, SPRING, expression);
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
        return DurationStyle.detectAndParse(value, ChronoUnit.MILLIS);
    }
}
