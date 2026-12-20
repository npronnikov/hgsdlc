package ru.hgd.sdlc.scheduler;

import org.springframework.core.env.Environment;
import org.springframework.scheduling.support.CronExpression;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

public final class SchedulerJobCatalog {
    private final Environment environment;
    private final Map<SchedulerJobName, Duration> initialDelays;
    private final Map<SchedulerJobName, SchedulerJobDefinition> definitions = new EnumMap<>(SchedulerJobName.class);

    public SchedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing) {
        this(environment, timing, Map.of());
    }

    SchedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing,
                        Map<SchedulerJobName, Duration> initialDelays) {
        this.environment = environment;
        this.initialDelays = Map.copyOf(initialDelays);
        fixed(SchedulerJobName.RUN_SCHEDULE_DISPATCH, SchedulerTimingDefaults.RUN_SCHEDULE_DISPATCH);
        fixed(SchedulerJobName.PR_QUEUE, SchedulerTimingDefaults.PR_QUEUE);
        fixed(SchedulerJobName.CATALOG_PR_QUEUE, SchedulerTimingDefaults.CATALOG_PR_QUEUE);
        fixed(SchedulerJobName.BENCHMARK_DISPATCH, SchedulerTimingDefaults.BENCHMARK_DISPATCH);
        fixed(SchedulerJobName.BENCHMARK_EVIDENCE, SchedulerTimingDefaults.BENCHMARK_EVIDENCE);
        fixed(SchedulerJobName.BENCHMARK_JUDGE, SchedulerTimingDefaults.BENCHMARK_JUDGE);
        fixed(SchedulerJobName.BENCHMARK_REPORT, SchedulerTimingDefaults.BENCHMARK_JUDGE);
        fixed(SchedulerJobName.WORKER_EXTERNAL_GATE_POLL, () -> Duration.ZERO,
                timing::externalGatePollInterval);
        cron(SchedulerJobName.ASSISTANT_CHAT_EXPIRY, SchedulerTimingDefaults.ASSISTANT_CHAT_EXPIRY);
        cron(SchedulerJobName.WORKER_METRIC_PRUNE, SchedulerTimingDefaults.WORKER_METRIC_PRUNE);
        cron(SchedulerJobName.IDEMPOTENCY_PRUNE, SchedulerTimingDefaults.IDEMPOTENCY_PRUNE);
        fixed(SchedulerJobName.NOTIFICATION_DELIVERY, () -> Duration.ZERO,
                () -> configuredDelay("hgsdlc.notifications.delivery-interval", "10s"));
        fixed(SchedulerJobName.SCHEDULER_WORKER_SYNC, () -> Duration.ZERO,
                () -> configuredDelay("hgsdlc.scheduler.worker-sync-interval", "10s"));
        fixed(SchedulerJobName.SCHEDULER_HISTORY_PRUNE, () -> Duration.ofMinutes(1),
                () -> configuredDelay("hgsdlc.scheduler.history-prune-interval", "1h"));
    }

    public SchedulerJobDefinition get(SchedulerJobName job) {
        return definitions.get(job);
    }

    private Duration configuredDelay(String key, String fallback) {
        return SchedulerTimingDefaults.parseDuration(environment.getProperty(key, fallback));
    }

    private void fixed(SchedulerJobName name, SchedulerTimingDefaults.FixedDelay source) {
        fixed(name, source::initialDelay,
                () -> SchedulerTimingDefaults.parseDuration(environment.resolveRequiredPlaceholders(source.interval())));
    }

    private void fixed(SchedulerJobName name, Supplier<Duration> initialDelay, Supplier<Duration> interval) {
        Duration firstDelay = initialDelays.getOrDefault(name, initialDelay.get());
        definitions.put(name, new SchedulerJobDefinition() {
            @Override public SchedulerJobName name() { return name; }
            @Override public Timing timing() { return Timing.fixedDelay(interval.get(), firstDelay); }
            @Override public Instant firstDue(Instant now) {
                Duration delay = firstDelay;
                if (delay.isNegative()) throw new IllegalArgumentException("Initial delay cannot be negative");
                return now.plus(delay);
            }
            @Override public Instant nextDue(Instant completedAt) {
                Duration delay = interval.get();
                if (delay.isNegative() || delay.isZero()) {
                    throw new IllegalArgumentException("Scheduled job interval must be positive");
                }
                return completedAt.plus(delay);
            }
        });
    }

    private ZoneId cronZone() {
        return ZoneId.of(environment.getProperty("hgsdlc.scheduler.zone", ZoneId.systemDefault().getId()));
    }

    private void cron(SchedulerJobName name, String expression) {
        CronExpression cron = CronExpression.parse(expression);
        definitions.put(name, new SchedulerJobDefinition() {
            @Override public SchedulerJobName name() { return name; }
            @Override public Timing timing() { return Timing.cron(expression, cronZone()); }
            @Override public Instant firstDue(Instant now) { return nextDue(now); }
            @Override public Instant nextDue(Instant completedAt) {
                ZoneId zone = cronZone();
                return cron.next(ZonedDateTime.ofInstant(completedAt, zone)).toInstant();
            }
        });
    }
}
