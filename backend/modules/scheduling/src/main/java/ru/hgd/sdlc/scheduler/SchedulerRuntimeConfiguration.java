package ru.hgd.sdlc.scheduler;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDirectory;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryRetentionPolicy;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;
import ru.hgd.sdlc.application.scheduling.RunRetentionCronPolicy;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.Map;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'worker' && ${hgsdlc.scheduler.enabled:false}")
public class SchedulerRuntimeConfiguration {
    public record SchedulerJobSelection(Set<SchedulerJobName> jobs, Map<SchedulerJobName, Duration> initialDelays) {
        public SchedulerJobSelection {
            jobs = Set.copyOf(jobs);
            initialDelays = Map.copyOf(initialDelays);
        }

        public SchedulerJobSelection(Set<SchedulerJobName> jobs) {
            this(jobs, Map.of());
        }
    }

    @Bean
    SchedulerJobSelection schedulerJobSelection() {
        return new SchedulerJobSelection(EnumSet.allOf(SchedulerJobName.class));
    }

    @Bean
    SchedulerJobCatalog schedulerJobCatalog(Environment environment, SchedulerTimingDefaults timing,
                                            SchedulerJobSelection selection, RunRetentionCronPolicy retentionCron) {
        return new SchedulerJobCatalog(environment, timing, selection.initialDelays(), retentionCron);
    }

    @Bean
    SchedulerJobProcessor schedulerJobProcessor(SchedulerInvocationJournal journal, SchedulerInvocationExecutor executor,
                                               SchedulerWorkerDelivery workers, Environment environment) {
        return new SchedulerJobProcessor(journal, executor, workers,
                environment.getProperty("hgsdlc.scheduler.max-delivery-attempts", Integer.class, 3));
    }

    @Bean
    @DependsOnDatabaseInitialization
    SchedulerEngine schedulerEngine(DataSource datasource, SchedulerInvocationJournal journal, SchedulerJobCatalog catalog,
                                    SchedulerJobProcessor processor, Environment environment, List<ScheduledJobHandler> handlers,
                                    SchedulerJobSelection selection) {
        Set<SchedulerJobName> enabled = selection.jobs();
        if (!enabled.contains(SchedulerJobName.SCHEDULER_WORKER_SYNC)
                && enabled.stream().anyMatch(job -> job.scope() == SchedulerJobName.Scope.WORKER)) {
            throw new IllegalStateException("Scheduler job selection requires scheduler-worker-sync when worker jobs are enabled");
        }
        for (SchedulerJobName job : enabled) {
            if (job.scope() == SchedulerJobName.Scope.GLOBAL && handlers.stream().noneMatch(handler -> handler.job() == job)) {
                throw new IllegalStateException("Scheduled global job lacks a handler: " + job.id());
            }
        }
        var config = new SchedulerEngine.Configuration(
                environment.getProperty("hgsdlc.scheduler.threads", Integer.class, 4),
                environment.getProperty("hgsdlc.scheduler.polling-interval", Duration.class, Duration.ofSeconds(1)),
                environment.getProperty("hgsdlc.scheduler.heartbeat-interval", Duration.class, Duration.ofSeconds(15)),
                environment.getProperty("hgsdlc.scheduler.missed-heartbeats-limit", Integer.class, 4),
                environment.getProperty("hgsdlc.scheduler.retry-delay", Duration.class, Duration.ofSeconds(2)),
                environment.getProperty("hgsdlc.scheduler.shutdown-max-wait", Duration.class, Duration.ofSeconds(20)));
        return new SchedulerEngine(datasource, journal, catalog, processor, Clock.systemUTC(), enabled, config);
    }

    @Bean
    SchedulerDiagnostics schedulerDiagnostics(SchedulerEngine engine, SchedulerJobCatalog catalog,
                                              SchedulerHistoryQueries history, SchedulerWorkerDirectory directory,
                                              JdbcTemplate jdbc) {
        return new SchedulerDiagnostics(engine, catalog, history, directory, jdbc, Clock.systemUTC());
    }

    @Bean
    HealthIndicator schedulerHealthIndicator(SchedulerDiagnostics diagnostics) {
        return diagnostics::health;
    }

    @Bean
    ScheduledJobHandler schedulerWorkerSync(SchedulerWorkerDirectory directory, ObjectProvider<SchedulerEngine> engine) {
        return new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.SCHEDULER_WORKER_SYNC; }
            @Override public SchedulerJobResult execute(Context context) {
                var ready = directory.workers().stream()
                        .filter(SchedulerWorkerDirectory.Worker::ready)
                        .map(SchedulerWorkerDirectory.Worker::workerId).toList();
                engine.getObject().reconcileWorkers(ready);
                engine.getObject().reconcileRetentionCron();
                return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(ready.size(), 0, 0, 0));
            }
        };
    }

    @Bean
    ScheduledJobHandler schedulerHistoryPrune(SchedulerInvocationJournal journal, SchedulerHistoryRetentionPolicy retention,
                                               ObjectProvider<SchedulerEngine> engine) {
        return new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return SchedulerJobName.SCHEDULER_HISTORY_PRUNE; }
            @Override public SchedulerJobResult execute(Context context) {
                int days = retention.retentionDays();
                if (days < 1) throw new IllegalArgumentException("Invalid scheduler history retention");
                engine.getObject().reconcileAdvancementMarkers();
                var cutoff = Clock.systemUTC().instant().minus(Duration.ofDays(days));
                long deleted = 0;
                for (int batch = 0; batch < 10; batch++) {
                    int count = context.transaction(() -> journal.pruneHistory(cutoff, 1000));
                    deleted += count;
                    if (count < 1000) break;
                }
                return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(deleted, 0, 0, 0));
            }
        };
    }
}
