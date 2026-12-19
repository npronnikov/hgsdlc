package ru.hgd.sdlc.application.scheduling;

import org.springframework.boot.convert.DurationStyle;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** Common timing configuration for migrated jobs and their legacy timer fixtures. */
public record SchedulerTimingDefaults(Duration externalGatePollInterval) {
    public record FixedDelay(String interval, String initialDelay) {}

    public static final String ASSISTANT_CHAT_EXPIRY = "0 11 * * * *";
    public static final String WORKER_METRIC_PRUNE = "0 0 4 * * *";
    public static final String IDEMPOTENCY_PRUNE = "0 0 * * * *";

    public static final FixedDelay RUN_SCHEDULE_DISPATCH = new FixedDelay(
            "${runtime.scheduler.run-schedules.dispatch-interval-ms:${runtime.schedule.dispatch-interval-ms:30000}}",
            "${runtime.scheduler.run-schedules.dispatch-initial-delay-ms:${runtime.schedule.dispatch-initial-delay-ms:10000}}");
    public static final FixedDelay PR_QUEUE = new FixedDelay(
            "${runtime.pr-queue.interval-ms:${runtime.pr-state-poll-interval-ms:30000}}",
            "${runtime.pr-queue.initial-delay-ms:${runtime.pr-state-poll-initial-delay-ms:20000}}");
    public static final FixedDelay CATALOG_PR_QUEUE = PR_QUEUE;
    public static final FixedDelay BENCHMARK_DISPATCH = new FixedDelay(
            "${benchmark.dispatch-interval-ms:60000}", "${benchmark.dispatch-initial-delay-ms:15000}");
    public static final FixedDelay BENCHMARK_EVIDENCE = new FixedDelay(
            "${benchmark.evidence-interval-ms:30000}", "${benchmark.evidence-initial-delay-ms:18000}");
    public static final FixedDelay BENCHMARK_JUDGE = new FixedDelay(
            "${benchmark.judge-interval-ms:30000}", "${benchmark.judge-initial-delay-ms:22000}");

    public static Duration parseDuration(String value) {
        return DurationStyle.detectAndParse(value, ChronoUnit.MILLIS);
    }
}
