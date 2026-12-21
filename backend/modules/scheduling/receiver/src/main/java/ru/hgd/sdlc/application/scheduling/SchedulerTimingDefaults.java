package ru.hgd.sdlc.application.scheduling;

import org.springframework.boot.convert.DurationStyle;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** Common timing configuration for Scheduler jobs. */
public record SchedulerTimingDefaults(Duration externalGatePollInterval) {
    public record FixedDelay(String interval, Duration initialDelay) {}

    public static final String ASSISTANT_CHAT_EXPIRY = "0 11 * * * *";
    public static final String SYSTEM_DATA_PRUNE = "0 0 4 * * *";
    public static final String USER_ACTIVITY_CLEANUP = "${audit.user-activity.cleanup-cron:0 17 3 * * *}";
    public static final String USER_ACTIVITY_INTEGRITY_CHECK = "${audit.user-activity.integrity-cron:0 47 3 * * *}";

    public static final FixedDelay RUN_SCHEDULE_DISPATCH = new FixedDelay(
            "${runtime.scheduler.run-schedules.dispatch-interval-ms:30000}",
            Duration.ofSeconds(10));
    public static final FixedDelay PR_QUEUE = new FixedDelay(
            "${runtime.pr-queue.interval-ms:60000}",
            Duration.ofSeconds(20));
    public static final FixedDelay CATALOG_PR_QUEUE = PR_QUEUE;
    public static final FixedDelay BENCHMARK_DISPATCH = new FixedDelay(
            "${benchmark.dispatch-interval-ms:60000}", Duration.ofSeconds(15));
    public static final FixedDelay BENCHMARK_EVIDENCE = new FixedDelay(
            "${benchmark.evidence-interval-ms:60000}", Duration.ofSeconds(18));
    public static final FixedDelay BENCHMARK_JUDGE = new FixedDelay(
            "${benchmark.judge-interval-ms:60000}", Duration.ofSeconds(22));

    public static Duration parseDuration(String value) {
        return DurationStyle.detectAndParse(value, ChronoUnit.MILLIS);
    }
}
