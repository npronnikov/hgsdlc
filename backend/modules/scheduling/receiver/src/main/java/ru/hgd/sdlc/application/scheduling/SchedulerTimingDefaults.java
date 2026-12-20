package ru.hgd.sdlc.application.scheduling;

import org.springframework.boot.convert.DurationStyle;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** Common timing configuration for Scheduler jobs. */
public record SchedulerTimingDefaults(Duration externalGatePollInterval) {
    public record FixedDelay(String interval, Duration initialDelay) {}

    public static final String ASSISTANT_CHAT_EXPIRY = "0 11 * * * *";
    public static final String WORKER_METRIC_PRUNE = "0 0 4 * * *";
    public static final String IDEMPOTENCY_PRUNE = "0 0 * * * *";

    public static final FixedDelay RUN_SCHEDULE_DISPATCH = new FixedDelay(
            "${runtime.scheduler.run-schedules.dispatch-interval-ms:30000}",
            Duration.ofSeconds(10));
    public static final FixedDelay PR_QUEUE = new FixedDelay(
            "${runtime.pr-queue.interval-ms:30000}",
            Duration.ofSeconds(20));
    public static final FixedDelay CATALOG_PR_QUEUE = PR_QUEUE;
    public static final FixedDelay BENCHMARK_DISPATCH = new FixedDelay(
            "${benchmark.dispatch-interval-ms:60000}", Duration.ofSeconds(15));
    public static final FixedDelay BENCHMARK_EVIDENCE = new FixedDelay(
            "${benchmark.evidence-interval-ms:30000}", Duration.ofSeconds(18));
    public static final FixedDelay BENCHMARK_JUDGE = new FixedDelay(
            "${benchmark.judge-interval-ms:30000}", Duration.ofSeconds(22));

    public static Duration parseDuration(String value) {
        return DurationStyle.detectAndParse(value, ChronoUnit.MILLIS);
    }
}
