package ru.hgd.sdlc.scheduler;

import org.springframework.core.env.Environment;
import org.springframework.scheduling.support.CronExpression;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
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
    private final Map<SchedulerJobName, SchedulerJobDefinition> definitions = new EnumMap<>(SchedulerJobName.class);

    public SchedulerJobCatalog(Environment environment) {
        this.environment = environment;
        fixed(SchedulerJobName.RUN_SCHEDULE_DISPATCH, SystemJobs.RUN_SCHEDULE_DISPATCH);
        fixed(SchedulerJobName.PR_QUEUE, SystemJobs.PR_QUEUE);
        fixed(SchedulerJobName.CATALOG_PR_QUEUE, SystemJobs.CATALOG_PR_QUEUE);
        fixed(SchedulerJobName.BENCHMARK_DISPATCH, SystemJobs.BENCHMARK_DISPATCH);
        fixed(SchedulerJobName.BENCHMARK_EVIDENCE, SystemJobs.BENCHMARK_EVIDENCE);
        fixed(SchedulerJobName.BENCHMARK_JUDGE, SystemJobs.BENCHMARK_JUDGE);
        fixed(SchedulerJobName.BENCHMARK_REPORT, SystemJobs.BENCHMARK_JUDGE);
        fixed(SchedulerJobName.WORKER_EXTERNAL_GATE_POLL, () -> Duration.ZERO,
                () -> ExternalGateProperties.POLL_INTERVAL);
        cron(SchedulerJobName.ASSISTANT_CHAT_EXPIRY, SystemJobs.ASSISTANT_CHAT_EXPIRY.expression());
        cron(SchedulerJobName.WORKER_METRIC_PRUNE, SystemJobs.WORKER_METRIC_PRUNE.expression());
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
        return SystemJobs.parseDuration(environment.getProperty(key, fallback));
    }

    private void fixed(SchedulerJobName name, SystemJobs.FixedDelay source) {
        fixed(name, () -> {
            String value = environment.resolveRequiredPlaceholders(source.initialDelay());
            return value.isBlank() ? Duration.ZERO : SystemJobs.parseDuration(value);
        }, () -> SystemJobs.parseDuration(environment.resolveRequiredPlaceholders(source.interval())));
    }

    private void fixed(SchedulerJobName name, Supplier<Duration> initialDelay, Supplier<Duration> interval) {
        definitions.put(name, new SchedulerJobDefinition() {
            @Override public SchedulerJobName name() { return name; }
            @Override public Timing timing() { return Timing.fixedDelay(interval.get(), initialDelay.get()); }
            @Override public Instant firstDue(Instant now) {
                Duration delay = initialDelay.get();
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
