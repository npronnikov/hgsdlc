package ru.hgd.sdlc.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerName;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceCurrentlyExecutingException;
import com.github.kagkarlsson.scheduler.exceptions.ExecutionException;
import com.github.kagkarlsson.scheduler.serializer.JacksonSerializer;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Control-plane engine. Instantiate only in API or standalone, after Liquibase initialization. */
public final class SchedulerEngine implements SmartLifecycle, SchedulerScheduleQueries {
    private static final Logger log = LoggerFactory.getLogger(SchedulerEngine.class);

    private final SchedulerInvocationJournal journal;
    private final SchedulerJobCatalog catalog;
    private final SchedulerJobProcessor processor;
    private final Clock clock;
    private final Configuration configuration;
    private final Map<SchedulerJobName, Task<SchedulerTaskData>> tasks = new EnumMap<>(SchedulerJobName.class);
    private final Scheduler scheduler;
    private final JdbcTemplate jdbc;
    private final JacksonSerializer serializer;
    private volatile boolean running;

    public SchedulerEngine(DataSource datasource, SchedulerInvocationJournal journal, SchedulerJobCatalog catalog,
                           SchedulerJobProcessor processor, Clock clock, Set<SchedulerJobName> enabledJobs,
                           Configuration configuration) {
        this.journal = journal;
        this.catalog = catalog;
        this.processor = processor;
        this.clock = clock;
        this.configuration = configuration;
        this.jdbc = new JdbcTemplate(datasource);
        for (SchedulerJobName job : enabledJobs) {
            tasks.put(job, newTask(job));
        }
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        serializer = new JacksonSerializer(mapper);
        scheduler = Scheduler.create(datasource, List.copyOf(tasks.values())).threads(configuration.threads())
                .schedulerName(new SchedulerName.Fixed("hgsdlc-" + UUID.randomUUID()))
                .serializer(serializer)
                .pollingInterval(configuration.pollingInterval())
                .heartbeatInterval(configuration.heartbeatInterval())
                .missedHeartbeatsLimit(configuration.missedHeartbeatsLimit())
                .shutdownMaxWait(configuration.shutdownMaxWait())
                .pollUsingFetch(0.5, 1.0)
                .build();
    }

    public record Configuration(int threads, Duration pollingInterval, Duration heartbeatInterval,
                                int missedHeartbeatsLimit, Duration retryDelay, Duration shutdownMaxWait) {
        public static Configuration defaults() {
            return new Configuration(4, Duration.ofSeconds(1), Duration.ofSeconds(15), 4,
                    Duration.ofSeconds(2), Duration.ofSeconds(20));
        }
    }

    private Task<SchedulerTaskData> newTask(SchedulerJobName job) {
        return Tasks.custom(job.id(), SchedulerTaskData.class)
                .onDeadExecutionRevive()
                .onFailure(new FailureHandler.OnFailureRetryLater<>(configuration.retryDelay()))
                .execute((instance, context) -> {
                    SchedulerTaskData data = instance.getData();
                    if (data.job() != job || !instance.getId().equals(data.instanceId())) {
                        throw new IllegalStateException("Scheduled task data does not match registered instance");
                    }
                    journal.markSuperseded(data);
                    var result = processor.process(data);
                    return (completed, operations) -> {
                        if (!result.state().terminal()) {
                            operations.reschedule(completed, completed.getTimeDone().plus(configuration.retryDelay()), data);
                            return;
                        }
                        SchedulerTaskData next = job == SchedulerJobName.RUN_RETENTION_PURGE
                                ? retentionTask(catalog.retentionSchedule(completed.getTimeDone()))
                                : SchedulerTaskData.create(job, data.workerId(), catalog.get(job).nextDue(completed.getTimeDone()));
                        operations.reschedule(completed, next.scheduledFor(), next);
                        // Engine completion is a separate commit. Terminal replay remains safe until advancement.
                        try {
                            journal.markAdvanced(data.invocationId());
                        } catch (RuntimeException unavailable) {
                            log.warn("Scheduler advancement marker unavailable for {}", data.invocationId());
                        }
                    };
                });
    }

    public boolean ensureScheduled(SchedulerTaskData data) {
        Task<SchedulerTaskData> task = tasks.get(data.job());
        if (task == null) throw new IllegalArgumentException("Scheduler job is not enabled");
        return scheduler.scheduleIfNotExists(task.instance(data.instanceId(), data), data.scheduledFor());
    }

    private SchedulerTaskData retentionTask(SchedulerJobCatalog.RetentionSchedule schedule) {
        return SchedulerTaskData.create(SchedulerJobName.RUN_RETENTION_PURGE, null, schedule.due(), schedule.cron());
    }

    /** Reconcile an unclaimed retention window against the shared cron. Preserve accepted/retried invocations. */
    public void reconcileRetentionCron() {
        var job = SchedulerJobName.RUN_RETENTION_PURGE;
        if (!tasks.containsKey(job)) return;
        var persisted = jdbc.query("""
                SELECT task_data, version FROM scheduled_tasks
                WHERE task_name = ? AND task_instance = ? AND picked = FALSE
                    AND COALESCE(consecutive_failures, 0) = 0
                """, (rs, row) -> new RetentionRow(serializer.deserialize(SchedulerTaskData.class, rs.getBytes("task_data")),
                rs.getLong("version")), job.id(), SchedulerJobName.GLOBAL_INSTANCE).stream().findFirst();
        // Read settings after the row, so a newer reconciliation cannot be overwritten by this snapshot.
        var schedule = catalog.retentionSchedule(clock.instant());
        if (persisted.isEmpty()) {
            ensureScheduled(retentionTask(schedule));
            return;
        }
        var current = persisted.orElseThrow();
        if (Objects.equals(current.task().appliedCron(), schedule.cron())
                && (Schedule.NEVER.equals(current.task().scheduledFor()) == Schedule.NEVER.equals(schedule.due()))) return;
        if (journal.find(current.task().invocationId()).isPresent()) return;
        var next = retentionTask(schedule);
        // db-scheduler's version is also used when picking a fetched row. Replace the time and its payload
        // in one CAS so either that pick or this revision wins; neither can overwrite the other.
        jdbc.update("""
                UPDATE scheduled_tasks SET execution_time = ?, task_data = ?, version = version + 1
                WHERE task_name = ? AND task_instance = ? AND version = ? AND picked = FALSE
                    AND NOT EXISTS (SELECT 1 FROM scheduler_job_executions WHERE invocation_id = ?)
                """, Timestamp.from(next.scheduledFor()), serializer.serialize(next), job.id(), next.instanceId(),
                current.version(), current.task().invocationId());
    }

    private record RetentionRow(SchedulerTaskData task, long version) {}

    /** Reconcile only exact READY workers. Picked or accepted work retains its original invocation. */
    public void reconcileWorkers(Collection<String> readyWorkerIds) {
        Set<String> ready = Set.copyOf(readyWorkerIds);
        for (SchedulerJobName job : tasks.keySet()) {
            if (job.scope() != SchedulerJobName.Scope.WORKER) continue;
            for (String worker : ready) {
                ensureScheduled(SchedulerTaskData.create(job, worker, catalog.get(job).firstDue(clock.instant())));
            }
            for (var execution : scheduler.getScheduledExecutionsForTask(job.id(), SchedulerTaskData.class)) {
                if (execution.isPicked()) continue;
                SchedulerTaskData task = execution.getData();
                boolean available = ready.contains(task.workerId());
                Instant due = execution.getExecutionTime();
                Instant nextTime = due;
                if (available && Schedule.NEVER.equals(due)) {
                    nextTime = clock.instant();
                } else if (!available && !Schedule.NEVER.equals(due)
                        && journal.find(task.invocationId()).isEmpty()) {
                    nextTime = Schedule.NEVER;
                }
                if (!nextTime.equals(due)) {
                    try {
                        scheduler.reschedule(tasks.get(job).instance(task.instanceId()), nextTime);
                    } catch (TaskInstanceCurrentlyExecutingException | ExecutionException concurrentPick) {
                        // Another engine can pick or advance between the read and its compare-and-set.
                        var latest = scheduler.getScheduledExecution(tasks.get(job).instance(task.instanceId()));
                        if (latest.isPresent() && !latest.get().isPicked()
                                && latest.get().getExecutionTime().equals(due)) throw concurrentPick;
                    }
                }
            }
        }
    }

    public void reconcileAdvancementMarkers() {
        for (SchedulerJobName job : tasks.keySet()) {
            for (var entry : scheduler.getScheduledExecutionsForTask(job.id(), SchedulerTaskData.class)) {
                journal.markSuperseded(entry.getData());
            }
        }
    }

    @Override public List<Entry> schedules(SchedulerJobName filter) {
        List<Entry> result = new ArrayList<>();
        for (SchedulerJobName job : tasks.keySet()) {
            if (filter != null && job != filter) continue;
            for (var entry : scheduler.getScheduledExecutionsForTask(job.id(), SchedulerTaskData.class)) {
                SchedulerTaskData data = entry.getData();
                result.add(new Entry(data, entry.getExecutionTime(), Schedule.NEVER.equals(entry.getExecutionTime()),
                        entry.isPicked(), entry.getPickedBy(), entry.getLastSuccess(), entry.getLastFailure(),
                        entry.getConsecutiveFailures(), journal.find(data.invocationId()).orElse(null)));
            }
        }
        return List.copyOf(result);
    }

    @Override public synchronized void start() {
        if (running) return;
        for (SchedulerJobName job : tasks.keySet()) {
            if (job.scope() == SchedulerJobName.Scope.GLOBAL && job != SchedulerJobName.RUN_RETENTION_PURGE) {
                ensureScheduled(SchedulerTaskData.create(job, null, catalog.get(job).firstDue(clock.instant())));
            }
        }
        reconcileRetentionCron();
        scheduler.start();
        running = true;
    }

    @Override public synchronized void stop() {
        if (!running) return;
        try {
            scheduler.stop();
        } finally {
            running = false;
        }
    }

    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return Integer.MAX_VALUE - 100; }
}
