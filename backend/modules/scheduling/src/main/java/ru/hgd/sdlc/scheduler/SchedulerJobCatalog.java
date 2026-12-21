package ru.hgd.sdlc.scheduler;

import com.github.kagkarlsson.scheduler.task.schedule.Schedule;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.support.CronExpression;
import ru.hgd.sdlc.application.scheduling.RunRetentionCronPolicy;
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
    private final RunRetentionCronPolicy retentionCron;
    private final Map<SchedulerJobName, SchedulerJobDefinition> definitions = new EnumMap<>(SchedulerJobName.class);

    public SchedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing) {
        this(environment, timing, Map.of());
    }

    SchedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing,
                        Map<SchedulerJobName, Duration> initialDelays) {
        this(environment, timing, initialDelays, () -> "0 0 3 * * *");
    }

    SchedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing,
                        Map<SchedulerJobName, Duration> initialDelays, RunRetentionCronPolicy retentionCron) {
        this.environment = environment;
        this.initialDelays = Map.copyOf(initialDelays);
        this.retentionCron = retentionCron;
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
        cron(SchedulerJobName.SYSTEM_DATA_PRUNE, SchedulerTimingDefaults.SYSTEM_DATA_PRUNE);
        // расписание обслуживания журнала действий задаётся настройкой развертывания
        cron(SchedulerJobName.USER_ACTIVITY_CLEANUP,
                environment.resolveRequiredPlaceholders(SchedulerTimingDefaults.USER_ACTIVITY_CLEANUP));
        cron(SchedulerJobName.USER_ACTIVITY_INTEGRITY_CHECK,
                environment.resolveRequiredPlaceholders(SchedulerTimingDefaults.USER_ACTIVITY_INTEGRITY_CHECK));
        definitions.put(SchedulerJobName.RUN_RETENTION_PURGE, new SchedulerJobDefinition() {
            @Override public SchedulerJobName name() { return SchedulerJobName.RUN_RETENTION_PURGE; }
            @Override public Timing timing() { return Timing.cron(retentionCron.cron(), cronZone()); }
            @Override public Instant firstDue(Instant now) { return nextDue(now); }
            @Override public Instant nextDue(Instant completedAt) { return retentionSchedule(completedAt).due(); }
        });
        fixed(SchedulerJobName.NOTIFICATION_DELIVERY, () -> Duration.ZERO,
                () -> configuredDelay("hgsdlc.notifications.delivery-interval", "30s"));
        fixed(SchedulerJobName.SCHEDULER_WORKER_SYNC, () -> Duration.ZERO,
                () -> configuredDelay("hgsdlc.scheduler.worker-sync-interval", "30s"));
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

    record RetentionSchedule(String cron, Instant due) {}

    RetentionSchedule retentionSchedule(Instant after) {
        String expression = retentionCron.cron();
        ZonedDateTime cursor = ZonedDateTime.ofInstant(after, cronZone());
        ZonedDateTime next;
        try {
            next = CronExpression.parse(expression).next(cursor);
        } catch (IllegalArgumentException invalid) {
            next = null;
        }
        // Existing settings may contain an expression with no future occurrence. Pause only this job.
        return new RetentionSchedule(expression, next == null ? Schedule.NEVER : next.toInstant());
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
