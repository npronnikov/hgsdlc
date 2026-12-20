package ru.hgd.sdlc.scheduler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDirectory;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerDiagnosticsQuery;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Read-only view shared by all API replicas. It never routes an execution or acquires its lease. */
public final class SchedulerDiagnostics implements SchedulerDiagnosticsQuery {
    private static final Logger log = LoggerFactory.getLogger(SchedulerDiagnostics.class);
    private final SchedulerEngine engine;
    private final SchedulerJobCatalog catalog;
    private final SchedulerHistoryQueries history;
    private final SchedulerWorkerDirectory directory;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private volatile Instant lastSuccessfulReadAt;

    public SchedulerDiagnostics(SchedulerEngine engine, SchedulerJobCatalog catalog, SchedulerHistoryQueries history,
                                SchedulerWorkerDirectory directory, JdbcTemplate jdbc, Clock clock) {
        this.engine = engine;
        this.catalog = catalog;
        this.history = history;
        this.directory = directory;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Snapshot snapshot() {
        Instant observedAt = clock.instant();
        try {
            Map<String, SchedulerWorkerDirectory.Worker> routes = directory.workers().stream()
                    .collect(Collectors.toMap(SchedulerWorkerDirectory.Worker::workerId, route -> route));
            List<Schedule> entries = engine.schedules(null).stream()
                    .map(entry -> schedule(entry, routes, observedAt))
                    .sorted(Comparator.comparing(Schedule::jobName).thenComparing(Schedule::instanceId))
                    .toList();
            lastSuccessfulReadAt = clock.instant();
            return new Snapshot(engine.isRunning(), true, observedAt, lastSuccessfulReadAt, entries);
        } catch (RuntimeException unavailable) {
            log.warn("Scheduler diagnostics read failed: {}", unavailable.getClass().getSimpleName());
            return new Snapshot(engine.isRunning(), false, observedAt, lastSuccessfulReadAt, List.of());
        }
    }

    public Health health() {
        boolean databaseAvailable;
        try {
            // Validate access to the planner's durable store without reading or locking task data.
            jdbc.query("SELECT 1 FROM scheduled_tasks LIMIT 1", rs -> null);
            lastSuccessfulReadAt = clock.instant();
            databaseAvailable = true;
        } catch (RuntimeException unavailable) {
            databaseAvailable = false;
        }
        boolean running = engine.isRunning();
        var builder = running && databaseAvailable ? Health.up() : Health.down();
        builder.withDetail("running", running).withDetail("databaseAvailable", databaseAvailable);
        if (lastSuccessfulReadAt != null) {
            builder.withDetail("lastSuccessfulReadAt", lastSuccessfulReadAt.toString());
        }
        return builder.build();
    }

    private Schedule schedule(SchedulerScheduleQueries.Entry entry, Map<String, SchedulerWorkerDirectory.Worker> routes,
                              Instant now) {
        var task = entry.task();
        var route = task.workerId() == null ? null : routes.get(task.workerId());
        boolean offline = task.workerId() != null && (entry.paused() || route == null
                || !route.ready());
        UUID incarnation = entry.execution() != null && entry.execution().target().incarnationId() != null
                ? entry.execution().target().incarnationId() : route == null ? null : route.incarnationId();
        SchedulerExecution last = history.latestCompletedExecution(task.job(), task.instanceId()).orElse(null);
        SchedulerExecution current = entry.execution();
        SchedulerExecution deliveryExecution = current != null ? current : last;
        SchedulerDeliveryAttempt delivery = deliveryExecution == null ? null
                : history.latestDelivery(deliveryExecution.task().invocationId()).orElse(null);
        Instant nextExecution = entry.paused() ? null : entry.nextExecution();
        long overdueMillis = nextExecution == null || nextExecution.isAfter(now) ? 0
                : Duration.between(nextExecution, now).toMillis();
        return new Schedule(task.jobName(), task.instanceId(), task.job().scope(), task.workerId(), incarnation,
                catalog.get(task.job()).timing(), status(entry, last, offline, now), nextExecution, overdueMillis,
                entry.picked(), entry.pickedBy(), entry.lastSuccess(), entry.lastFailure(), entry.consecutiveFailures(),
                current, last, delivery);
    }

    private static Status status(SchedulerScheduleQueries.Entry entry, SchedulerExecution last,
                                 boolean offline, Instant now) {
        if (offline) return Status.OFFLINE;
        if (entry.paused() && entry.task().job() == SchedulerJobName.RUN_RETENTION_PURGE) {
            return Status.FAILED;
        }
        SchedulerExecution current = entry.execution();
        if (current != null) {
            if (current.state() == SchedulerExecutionState.RUNNING && current.leaseExpiresAt() != null
                    && current.leaseExpiresAt().isAfter(now)) return Status.RUNNING;
            if (current.state() == SchedulerExecutionState.FAILED) return Status.FAILED;
            if (current.state() == SchedulerExecutionState.DEFERRED) return Status.DEFERRED;
            if (!current.state().terminal()) return Status.DEFERRED;
        }
        if (entry.picked()) return Status.RUNNING;
        if (entry.consecutiveFailures() > 0 || last != null && last.state() == SchedulerExecutionState.FAILED) return Status.FAILED;
        if (last != null && last.state() == SchedulerExecutionState.DEFERRED) return Status.DEFERRED;
        return Status.SCHEDULED;
    }

}
