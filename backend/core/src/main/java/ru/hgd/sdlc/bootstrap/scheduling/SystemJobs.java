package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** Расписания системных задач. Для fixed delay пауза отсчитывается от завершения предыдущего вызова. */
public final class SystemJobs {
    private static final String SPRING = "taskScheduler";
    public static final String WORKER_TIMERS = "owned-worker-timer";
    public static final String EXTERNAL_GATE_DEFAULT_MS = "5000";

    // Удаляет отозванные API-ключи, срок которых истёк более 30 дней назад. Ежедневно в 03:00 по зоне планировщика.
    public static final Cron API_KEY_CLEANUP = new Cron("api-key-cleanup", "0 0 3 * * *");

    // Закрывает чаты с завершённой сессией входа или истёкшим сроком хранения. Каждый час в HH:11 по зоне планировщика.
    public static final Cron ASSISTANT_CHAT_EXPIRY = new Cron("assistant-chat-expiry", "0 11 * * * *");

    // Лидер проверяет календарь и создаёт Run для наступивших окон. По умолчанию раз в 15 с, первый вызов через 10 с.
    public static final FixedDelay RUN_SCHEDULE_DISPATCH = springDelay("run-schedule-dispatch",
            "${runtime.scheduler.run-schedules.dispatch-interval-ms:${runtime.schedule.dispatch-interval-ms:15000}}",
            "${runtime.scheduler.run-schedules.dispatch-initial-delay-ms:${runtime.schedule.dispatch-initial-delay-ms:10000}}");

    // Сверяет состояние PR для Run, ожидающих слияния. По умолчанию раз в 30 с, первый вызов через 20 с.
    public static final FixedDelay RUN_PR_STATE = springDelay("run-pr-state",
            "${runtime.pr-state-poll-interval-ms:30000}", "${runtime.pr-state-poll-initial-delay-ms:20000}");

    // Проверяет слияние PR публикаций каталога. По умолчанию раз в минуту, первый вызов через 15 с.
    public static final FixedDelay PUBLICATION_PR_POLL = springDelay("publication-pr-poll",
            "${publication.pr-poll-interval-ms:60000}", "${publication.pr-poll-initial-delay-ms:15000}");

    // Повторяет отложенное удаление секретов внешних адаптеров. По умолчанию раз в 5 минут, первый вызов через 5 минут.
    public static final FixedDelay EXTERNAL_ADAPTER_SECRET_CLEANUP = springDelay("external-adapter-secret-cleanup",
            "${runtime.external-gate.secret-cleanup-interval-ms:300000}",
            "${runtime.external-gate.secret-cleanup-initial-delay-ms:300000}");
    private static final String BENCHMARK_DISPATCH_INTERVAL = "${benchmark.dispatch-interval-ms:5000}";
    private static final String BENCHMARK_DISPATCH_INITIAL = "${benchmark.dispatch-initial-delay-ms:15000}";

    // Готовит Run-кандидаты benchmark и сверяет состояние уже запущенных. По умолчанию раз в 5 с, впервые через 15 с.
    public static final FixedDelay BENCHMARK_DISPATCH = springDelay("benchmark-dispatch",
            BENCHMARK_DISPATCH_INTERVAL, BENCHMARK_DISPATCH_INITIAL);

    // Обрабатывает ожидающие Gate в benchmark. По умолчанию раз в 5 с, первый вызов через 15 с.
    public static final FixedDelay BENCHMARK_GATE_DISPATCH = springDelay("benchmark-gate-dispatch",
            BENCHMARK_DISPATCH_INTERVAL, BENCHMARK_DISPATCH_INITIAL);

    // Собирает материалы для сравнения исходного Run и кандидата. По умолчанию раз в 10 с, впервые через 18 с.
    public static final FixedDelay BENCHMARK_EVIDENCE = springDelay("benchmark-evidence",
            "${benchmark.evidence-interval-ms:10000}", "${benchmark.evidence-initial-delay-ms:18000}");

    // Передаёт ожидающие кейсы benchmark на оценку. По умолчанию раз в 10 с, первый вызов через 22 с.
    public static final FixedDelay BENCHMARK_JUDGE = springDelay("benchmark-judge",
            "${benchmark.judge-interval-ms:10000}", "${benchmark.judge-initial-delay-ms:22000}");

    // Лидер публикует отчёты сравнения benchmark. По умолчанию раз в 10 с, первый вызов через 25 с.
    public static final FixedDelay BENCHMARK_REPORT = springDelay("benchmark-report",
            "${benchmark.comparison-interval-ms:10000}", "${benchmark.comparison-initial-delay-ms:25000}");

    // Убирает завершившиеся или слишком долго простаивающие процессы ACP. Сразу при запуске таймера, затем раз в минуту.
    public static final FixedDelay ACP_PROCESS_SWEEP = springDelay("acp-process-sweep", "60000", "0");

    // Повторяет отложенную очистку ресурсов процессов ACP. Раз в минуту, первый вызов через минуту.
    public static final FixedDelay ACP_DEFERRED_CLEANUP = springDelay("acp-deferred-cleanup", "60000", "60000");

    // Закрывает простаивающие сессии ассистента и убирает оборванные соединения ACP. Сразу, затем раз в минуту.
    public static final FixedDelay ASSISTANT_ACP_SESSION_SWEEP = springDelay("assistant-acp-session-sweep", "60000", "0");

    // Обрабатывает очередь удаления локальных workspace. Первый вызов сразу, затем по умолчанию раз в 30 с.
    public static final FixedDelay WORKSPACE_CLEANUP_QUEUE = springDelay("workspace-cleanup-queue",
            "${hgsdlc.worker.cleanup-poll-interval:PT30S}", "0");

    // Лидер удаляет замеры worker старше настроенного срока хранения. Раз в минуту, первый вызов через минуту.
    public static final FixedDelay WORKER_METRIC_PRUNE = springDelay("worker-metric-prune", "60000", "60000");

    // Чистит workspace Run по сроку хранения и при нехватке места. Cron из БД, по умолчанию в начале каждого часа.
    public static final Job RUN_WORKSPACE_RETENTION = new Job("run-workspace-retention", SPRING,
            "database cron " + WorkspaceRetentionSettings.WORKSPACE_CLEANUP_CRON_KEY);

    // Записывает загрузку CPU и память. Первый замер сразу, затем по умолчанию каждые 10 с по fixed rate из БД.
    public static final Job SERVER_METRIC_SAMPLE = new Job("server-metric-sample", SPRING,
            "database fixed rate " + SettingsService.SERVER_METRIC_INTERVAL_SECONDS_KEY);

    public static final RuntimeInterval HEARTBEAT_INTERVAL = runtimeInterval("heartbeat-interval", 60);
    public static final RuntimeInterval QUEUE_INTERVAL = runtimeInterval("queue-poll-interval", 30);
    public static final RuntimeInterval ROUTE_INTERVAL = runtimeInterval("registry-refresh-interval", 60);

    // Обновляет отметку активности worker в реестре. Первый вызов сразу, затем по умолчанию раз в минуту, интервал из БД.
    public static final Job WORKER_HEARTBEAT = runtimeJob("worker-heartbeat", HEARTBEAT_INTERVAL);

    // Помечает worker с просроченным heartbeat. Первый вызов сразу, затем по умолчанию раз в минуту, интервал из БД.
    public static final Job WORKER_STALE_HEARTBEAT_SWEEP = runtimeJob("worker-stale-heartbeat-sweep", HEARTBEAT_INTERVAL);

    // Подбирает готовые к выполнению Run своего worker. Первый вызов сразу, затем по умолчанию раз в 30 с, интервал из БД.
    public static final Job WORKER_RUN_QUEUE = runtimeJob("worker-run-queue", QUEUE_INTERVAL);

    // Возобновляет подготовку прерванных снимков сбоя. Первый вызов сразу, затем по умолчанию раз в 30 с, интервал из БД.
    public static final Job WORKER_FAILURE_SNAPSHOT_RECOVERY = runtimeJob("worker-failure-snapshot-recovery", QUEUE_INTERVAL);

    // Обновляет локальный список адресов worker. Первый вызов сразу, затем по умолчанию раз в минуту, интервал из БД.
    public static final Job WORKER_ROUTE_REFRESH = runtimeJob("worker-route-refresh", ROUTE_INTERVAL);
    public static final Duration OPERATOR_SHUTDOWN_INTERVAL = Duration.ofSeconds(1);

    // Проверяет запрос оператора на остановку worker и продвигает остановку. Первый вызов сразу, затем раз в секунду.
    public static final Job WORKER_OPERATOR_SHUTDOWN = new Job("worker-operator-shutdown", WORKER_TIMERS,
            "fixed delay " + OPERATOR_SHUTDOWN_INTERVAL);
    public static final String EXTERNAL_GATE_DISPATCH_INTERVAL = "${runtime.external-gate.dispatch-interval-ms:" + EXTERNAL_GATE_DEFAULT_MS + "}";
    public static final String EXTERNAL_GATE_POLL_INTERVAL = "${runtime.external-gate.poll-interval-ms:" + EXTERNAL_GATE_DEFAULT_MS + "}";

    // Подбирает Run, для которых пора отправить или опросить External Gate. Первый вызов сразу, затем обычно раз в 5 с.
    // Пауза равна меньшему из интервалов отправки и опроса.
    public static final Job WORKER_EXTERNAL_GATE_QUEUE = new Job("worker-external-gate-queue", WORKER_TIMERS,
            "minimum of " + EXTERNAL_GATE_DISPATCH_INTERVAL + " and " + EXTERNAL_GATE_POLL_INTERVAL);

    public static final String WORKER_SETTINGS_INTERVAL_KEY = "runtime.worker.settings-poll-interval";
    public static final String WORKER_SETTINGS_DEFAULT = "${hgsdlc.worker.settings-poll-interval:60s}";

    // Сверяет настройки исполнения и таймеров. При старте, по умолчанию раз в минуту и вне очереди по локальному событию.
    public static final Job WORKER_SETTINGS_POLL = new Job("worker-settings-poll", "owned-worker-settings",
            "database " + WORKER_SETTINGS_INTERVAL_KEY + " or " + WORKER_SETTINGS_DEFAULT);
    public static final Duration MODEL_DISCOVERY_INTERVAL = Duration.ofSeconds(1);

    // Проверяет, пора ли обновить каталог моделей агентов. Первый вызов сразу, затем раз в секунду.
    public static final Job WORKER_MODEL_DISCOVERY = new Job("worker-model-discovery", "worker-model-discovery",
            "fixed delay " + MODEL_DISCOVERY_INTERVAL);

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
