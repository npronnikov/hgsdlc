package ru.hgd.sdlc.adapters.persistence.scheduling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerAdmission;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryQueries;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.List;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class JdbcSchedulerInvocationJournal implements SchedulerInvocationJournal, SchedulerHistoryQueries {
    private final JdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;
    private final ObjectMapper mapper = new ObjectMapper();
    private final SchedulerWorkerAdmission workerAdmission;
    private final TransactionTemplate journalTransaction;
    private final TransactionTemplate fencedTransaction;

    public JdbcSchedulerInvocationJournal(JdbcTemplate jdbc, PlatformTransactionManager transactions, SchedulerWorkerAdmission workerAdmission) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.dialect = RuntimePersistenceDialect.from(jdbc);
        this.workerAdmission = Objects.requireNonNull(workerAdmission);
        this.journalTransaction = new TransactionTemplate(transactions);
        journalTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.fencedTransaction = new TransactionTemplate(transactions);
    }

    @Override
    public SchedulerExecution createOrRead(SchedulerTaskData task) {
        try {
            return inJournal(() -> {
                insertIfAbsent(task);
                return requireSameTask(task, locked(task.invocationId()));
            });
        } catch (DuplicateKeyException concurrentH2Insert) {
            // H2's insert-if-absent may race. Roll back the original transaction before reading the winner.
            if (dialect != RuntimePersistenceDialect.H2) {
                throw concurrentH2Insert;
            }
            return inJournal(() -> requireSameTask(task, locked(task.invocationId())));
        }
    }

    private void insertIfAbsent(SchedulerTaskData task) {
        SchedulerTarget target = SchedulerTarget.initial(task);
        if (dialect == RuntimePersistenceDialect.H2) {
            jdbc.update("""
                    INSERT INTO scheduler_job_executions(invocation_id, job_name, instance_id, scheduled_for,
                        target_kind, worker_id, state, attempt_generation)
                    SELECT CAST(? AS UUID), ?, ?, CAST(? AS TIMESTAMP WITH TIME ZONE), ?, ?, 'PENDING', 0
                    WHERE NOT EXISTS (SELECT 1 FROM scheduler_job_executions WHERE invocation_id = ?)
                    """, task.invocationId(), task.jobName(), task.instanceId(), timestamp(task.scheduledFor()),
                    target.kind().name(), target.workerId(), task.invocationId());
        } else {
            jdbc.update("""
                    INSERT INTO scheduler_job_executions(invocation_id, job_name, instance_id, scheduled_for,
                        target_kind, worker_id, state, attempt_generation)
                    VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0) ON CONFLICT (invocation_id) DO NOTHING
                    """, task.invocationId(), task.jobName(), task.instanceId(), timestamp(task.scheduledFor()),
                    target.kind().name(), target.workerId());
        }
    }

    private SchedulerExecution requireSameTask(SchedulerTaskData task, SchedulerExecution execution) {
        // The applied cron belongs to the scheduling row, not to the accepted invocation's identity.
        SchedulerTaskData identity = new SchedulerTaskData(task.version(), task.jobName(), task.instanceId(),
                task.invocationId(), task.scheduledFor());
        if (!identity.equals(execution.task())) {
            throw new IllegalArgumentException("Invocation ID already belongs to a different scheduled task");
        }
        return execution;
    }

    @Override
    public Optional<SchedulerExecution> find(UUID invocationId) {
        return read(invocationId, false);
    }

    @Override
    public SchedulerExecution bindTarget(UUID invocationId, SchedulerTarget target) {
        if (!target.bound()) {
            throw new IllegalArgumentException("Cannot bind an unavailable worker incarnation");
        }
        return inJournal(() -> {
            SchedulerExecution execution = locked(invocationId);
            if (!target.matches(execution.task())) {
                throw new IllegalArgumentException("Target does not own scheduled invocation");
            }
            if (!execution.target().bound() && execution.state() == SchedulerExecutionState.PENDING) {
                jdbc.update("UPDATE scheduler_job_executions SET incarnation_id = ? WHERE invocation_id = ?",
                        target.incarnationId(), invocationId);
                return locked(invocationId);
            }
            // Retain the original binding through retries, including a newer incarnation of the same worker.
            return execution;
        });
    }

    @Override
    public SchedulerExecution.Claim claim(UUID invocationId, SchedulerTarget target, Duration leaseDuration) {
        requirePositive(leaseDuration);
        if (!target.bound()) {
            throw new IllegalArgumentException("A scheduled receiver requires an incarnation-bound target");
        }
        return inJournal(() -> {
            SchedulerExecution current = locked(invocationId);
            requireTarget(current, target);
            Instant now = now();
            if (current.state().terminal() || live(current, now) || !readyTarget(target)) {
                return new SchedulerExecution.Claim(current, null);
            }
            now = now(); // A registry lock can wait before acceptance.
            int generation = Math.addExact(current.attemptGeneration(), 1);
            jdbc.update("""
                    UPDATE scheduler_job_executions SET state = 'RUNNING', attempt_generation = ?,
                        started_at = ?, last_heartbeat_at = ?, lease_expires_at = ? WHERE invocation_id = ?
                    """, generation, timestamp(now), timestamp(now), timestamp(now.plus(leaseDuration)), invocationId);
            return new SchedulerExecution.Claim(locked(invocationId),
                    new SchedulerExecution.Lease(invocationId, target, generation));
        });
    }

    @Override
    public void release(SchedulerExecution.Lease lease) {
        inJournal(() -> {
            SchedulerExecution current = locked(lease.invocationId());
            if (owns(current, lease, now())) {
                jdbc.update("UPDATE scheduler_job_executions SET state = 'PENDING', lease_expires_at = NULL WHERE invocation_id = ?",
                        lease.invocationId());
            }
            return current;
        });
    }

    @Override
    public boolean hasActiveLease(UUID invocationId) {
        return find(invocationId).filter(execution -> live(execution, now())).isPresent();
    }

    @Override
    public boolean heartbeat(SchedulerExecution.Lease lease, Duration leaseDuration) {
        requirePositive(leaseDuration);
        return inJournal(() -> {
            Optional<SchedulerExecution> found = read(lease.invocationId(), true);
            Instant now = now();
            if (found.isEmpty() || !owns(found.get(), lease, now)) {
                return false;
            }
            jdbc.update("""
                    UPDATE scheduler_job_executions SET last_heartbeat_at = ?, lease_expires_at = ?
                    WHERE invocation_id = ?
                    """, timestamp(now), timestamp(now.plus(leaseDuration)), lease.invocationId());
            return true;
        });
    }

    @Override
    public <T> T inFence(SchedulerExecution.Lease lease, Supplier<T> transaction) {
        return fencedTransaction.execute(status -> {
            SchedulerExecution execution = locked(lease.invocationId());
            if (!owns(execution, lease, now()) || !readyTarget(lease.target()) || !owns(execution, lease, now())) {
                throw new SchedulerLeaseLostException();
            }
            // The caller's short domain transaction shares this row lock until commit.
            return transaction.get();
        });
    }

    @Override
    public SchedulerExecution complete(SchedulerExecution.Lease lease, SchedulerJobResult result) {
        return inJournal(() -> {
            SchedulerExecution current = locked(lease.invocationId());
            if (current.state().terminal() && sameGeneration(current, lease) && result.equals(current.result())) {
                return current;
            }
            Instant now = now();
            if (!owns(current, lease, now)) {
                throw new SchedulerLeaseLostException();
            }
            return writeResult(current, result, now);
        });
    }

    @Override
    public SchedulerExecution finishWithoutActiveLease(UUID invocationId, SchedulerJobResult result) {
        if (result.state() == SchedulerExecutionState.SUCCEEDED) {
            throw new IllegalArgumentException("A successful result requires an accepted execution lease");
        }
        return inJournal(() -> {
            SchedulerExecution current = locked(invocationId);
            Instant now = now();
            if (current.state().terminal() || live(current, now)) {
                return current;
            }
            return writeResult(current, result, now);
        });
    }

    private SchedulerExecution writeResult(SchedulerExecution current, SchedulerJobResult result, Instant now) {
        UUID invocationId = current.task().invocationId();
        jdbc.update("""
                UPDATE scheduler_job_executions SET state = ?, finished_at = ?, result_code = ?,
                    result_summary = ?, lease_expires_at = NULL WHERE invocation_id = ?
                """, result.state().name(), timestamp(now), result.code(), encode(result.summary()), invocationId);
        return locked(invocationId);
    }

    @Override
    public void markAdvanced(UUID invocationId) {
        inJournal(() -> {
            SchedulerExecution current = locked(invocationId);
            if (!current.state().terminal()) {
                throw new IllegalStateException("Cannot advance an unfinished scheduled invocation");
            }
            if (current.advancedAt() == null) {
                jdbc.update("UPDATE scheduler_job_executions SET advanced_at = ? WHERE invocation_id = ?",
                        timestamp(now()), invocationId);
            }
            abandonPendingDeliveries(invocationId);
            return current;
        });
    }

    @Override
    public void markSuperseded(SchedulerTaskData persistedTask) {
        inJournal(() -> {
            jdbc.update("""
                    UPDATE scheduler_job_executions SET advanced_at = ?
                    WHERE job_name = ? AND instance_id = ? AND scheduled_for < ?
                        AND state IN ('SUCCEEDED', 'DEFERRED', 'FAILED') AND advanced_at IS NULL
                    """, timestamp(now()), persistedTask.jobName(), persistedTask.instanceId(), timestamp(persistedTask.scheduledFor()));
            return jdbc.update("""
                    UPDATE scheduler_delivery_attempts SET response_at = ?, outcome = 'UNKNOWN', error_code = 'DELIVERY_INTERRUPTED'
                    WHERE outcome = 'PENDING' AND invocation_id IN (
                        SELECT invocation_id FROM scheduler_job_executions
                        WHERE job_name = ? AND instance_id = ? AND scheduled_for < ? AND advanced_at IS NOT NULL)
                    """, timestamp(now()), persistedTask.jobName(), persistedTask.instanceId(), timestamp(persistedTask.scheduledFor()));
        });
    }

    private void abandonPendingDeliveries(UUID invocationId) {
        jdbc.update("""
                UPDATE scheduler_delivery_attempts SET response_at = ?, outcome = 'UNKNOWN', error_code = 'DELIVERY_INTERRUPTED'
                WHERE invocation_id = ? AND outcome = 'PENDING'
                """, timestamp(now()), invocationId);
    }

    @Override
    public int pruneHistory(Instant olderThan, int limit) {
        if (limit < 1 || limit > 10000) {
            throw new IllegalArgumentException("Scheduler history batch must be between 1 and 10000");
        }
        return fencedTransaction.execute(status -> jdbc.update("""
                DELETE FROM scheduler_job_executions WHERE invocation_id IN (
                    SELECT invocation_id FROM scheduler_job_executions
                    WHERE state IN ('SUCCEEDED', 'DEFERRED', 'FAILED') AND advanced_at IS NOT NULL
                        AND finished_at < ? AND advanced_at < ?
                    ORDER BY finished_at, invocation_id LIMIT ?
                )
                """, timestamp(olderThan), timestamp(olderThan), limit));
    }

    @Override
    public SchedulerDeliveryAttempt beginDelivery(UUID invocationId, SchedulerDeliveryAttempt.Action action,
            SchedulerTarget target, UUID runId) {
        if (target.kind() != SchedulerJobName.Scope.WORKER || !target.bound()
                || (action == SchedulerDeliveryAttempt.Action.WAKE) != (runId != null)) {
            throw new IllegalArgumentException("Invalid scheduler delivery destination or action");
        }
        return inJournal(() -> {
            SchedulerExecution current = locked(invocationId);
            if (current.state().terminal()) {
                throw new IllegalStateException("Scheduled invocation already completed");
            }
            if (action == SchedulerDeliveryAttempt.Action.WAKE) {
                if (current.task().job() != SchedulerJobName.RUN_SCHEDULE_DISPATCH) {
                    throw new IllegalArgumentException("Only a calendar dispatch can record a Run wake");
                }
            } else {
                requireTarget(current, target);
            }
            UUID attemptId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO scheduler_delivery_attempts(id, invocation_id, action, target_id,
                        incarnation_id, run_id, sent_at, outcome) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                    """, attemptId, invocationId, action.name(), target.workerId(), target.incarnationId(),
                    runId, timestamp(now()));
            return delivery(attemptId, true);
        });
    }

    @Override
    public boolean hasPendingWake(UUID invocationId, UUID runId, SchedulerTarget target) {
        if (target.kind() != SchedulerJobName.Scope.WORKER || !target.bound()) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM scheduler_delivery_attempts d
                    JOIN scheduler_job_executions e ON e.invocation_id = d.invocation_id
                    WHERE d.invocation_id = ? AND d.run_id = ? AND d.target_id = ? AND d.incarnation_id = ?
                        AND d.action = 'WAKE' AND d.outcome = 'PENDING' AND e.job_name = 'run-schedule-dispatch')
                """, Boolean.class, invocationId, runId, target.workerId(), target.incarnationId()));
    }

    @Override
    public int countDeliveries(UUID invocationId, SchedulerDeliveryAttempt.Action action) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM scheduler_delivery_attempts WHERE invocation_id = ? AND action = ?",
                Integer.class, invocationId, action.name());
    }

    @Override
    public SchedulerDeliveryAttempt completeDelivery(UUID attemptId, SchedulerDeliveryAttempt.Result result) {
        return inJournal(() -> {
            SchedulerDeliveryAttempt current = delivery(attemptId, true);
            boolean interrupted = current.outcome() == SchedulerDeliveryAttempt.Outcome.UNKNOWN
                    && "DELIVERY_INTERRUPTED".equals(current.errorCode());
            if (current.outcome() != SchedulerDeliveryAttempt.Outcome.PENDING && !interrupted) {
                if (current.outcome() == result.outcome() && Objects.equals(current.httpStatus(), result.httpStatus())
                        && Objects.equals(current.errorCode(), result.errorCode())) {
                    return current;
                }
                throw new IllegalStateException("Delivery already has a different result");
            }
            jdbc.update("""
                    UPDATE scheduler_delivery_attempts SET response_at = ?, http_status = ?, outcome = ?, error_code = ?
                    WHERE id = ?
                    """, timestamp(now()), result.httpStatus(), result.outcome().name(), result.errorCode(), attemptId);
            return delivery(attemptId, true);
        });
    }

    private boolean readyTarget(SchedulerTarget target) {
        return target.kind() == SchedulerJobName.Scope.GLOBAL || workerAdmission.lockReady(target.workerId(), target.incarnationId());
    }

    private static void requireTarget(SchedulerExecution execution, SchedulerTarget expected) {
        if (!execution.target().equals(expected)) {
            throw new IllegalArgumentException("Scheduler receiver target does not match the journal binding");
        }
    }

    private static boolean sameGeneration(SchedulerExecution execution, SchedulerExecution.Lease lease) {
        return execution.attemptGeneration() == lease.generation() && execution.target().equals(lease.target());
    }

    private static boolean owns(SchedulerExecution execution, SchedulerExecution.Lease lease, Instant now) {
        return sameGeneration(execution, lease) && live(execution, now);
    }

    private static boolean live(SchedulerExecution execution, Instant now) {
        return execution.state() == SchedulerExecutionState.RUNNING && execution.leaseExpiresAt().isAfter(now);
    }

    private SchedulerExecution locked(UUID invocationId) {
        return read(invocationId, true).orElseThrow(() -> new IllegalArgumentException("Unknown scheduler invocation"));
    }

    private Optional<SchedulerExecution> read(UUID invocationId, boolean lock) {
        return jdbc.query("SELECT * FROM scheduler_job_executions WHERE invocation_id = ?" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> execution(rs), invocationId).stream().findFirst();
    }

    private SchedulerExecution execution(ResultSet rs) throws SQLException {
        SchedulerTaskData task = new SchedulerTaskData(1, rs.getString("job_name"), rs.getString("instance_id"),
                rs.getObject("invocation_id", UUID.class), instant(rs, "scheduled_for"));
        SchedulerTarget target = new SchedulerTarget(SchedulerJobName.Scope.valueOf(rs.getString("target_kind")),
                rs.getString("worker_id"), rs.getObject("incarnation_id", UUID.class));
        SchedulerExecutionState state = SchedulerExecutionState.valueOf(rs.getString("state"));
        SchedulerJobResult result = state.terminal()
                ? new SchedulerJobResult(state, rs.getString("result_code"), decode(rs.getString("result_summary"))) : null;
        return new SchedulerExecution(task, target, state, rs.getInt("attempt_generation"), instant(rs, "started_at"),
                instant(rs, "last_heartbeat_at"), instant(rs, "lease_expires_at"), instant(rs, "finished_at"),
                result, instant(rs, "advanced_at"));
    }

    private SchedulerDeliveryAttempt delivery(UUID attemptId, boolean lock) {
        return jdbc.query("SELECT * FROM scheduler_delivery_attempts WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> delivery(rs), attemptId).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown delivery attempt"));
    }

    private SchedulerDeliveryAttempt delivery(ResultSet rs) throws SQLException {
        return new SchedulerDeliveryAttempt(rs.getObject("id", UUID.class),
                rs.getObject("invocation_id", UUID.class),
                SchedulerDeliveryAttempt.Action.valueOf(rs.getString("action")),
                SchedulerTarget.worker(rs.getString("target_id"), rs.getObject("incarnation_id", UUID.class)),
                rs.getObject("run_id", UUID.class), instant(rs, "sent_at"), instant(rs, "response_at"),
                SchedulerDeliveryAttempt.Outcome.valueOf(rs.getString("outcome")),
                rs.getObject("http_status", Integer.class), rs.getString("error_code"));
    }

    @Override
    public List<SchedulerExecution> executions(Filter filter) {
        StringBuilder sql = new StringBuilder("SELECT * FROM scheduler_job_executions WHERE 1=1");
        List<Object> bindings = new ArrayList<>();
        if (filter.job() != null) {
            sql.append(" AND job_name = ?");
            bindings.add(filter.job().id());
        }
        if (filter.workerId() != null) {
            sql.append(" AND worker_id = ?");
            bindings.add(filter.workerId());
        }
        if (filter.state() != null) {
            sql.append(" AND state = ?");
            bindings.add(filter.state().name());
        }
        sql.append(" ORDER BY scheduled_for DESC, invocation_id DESC LIMIT ? OFFSET ?");
        bindings.add(filter.limit());
        bindings.add(filter.offset());
        return jdbc.query(sql.toString(), (rs, row) -> execution(rs), bindings.toArray());
    }

    @Override
    public List<SchedulerDeliveryAttempt> deliveries(UUID invocationId, int offset, int limit) {
        SchedulerHistoryQueries.pagination(offset, limit);
        return jdbc.query("""
                SELECT * FROM scheduler_delivery_attempts WHERE invocation_id = ?
                ORDER BY sent_at, id LIMIT ? OFFSET ?
                """, (rs, row) -> delivery(rs), invocationId, limit, offset);
    }

    @Override
    public Optional<SchedulerExecution> latestCompletedExecution(SchedulerJobName job, String instanceId) {
        return jdbc.query("""
                SELECT * FROM scheduler_job_executions
                WHERE job_name = ? AND instance_id = ? AND state IN ('SUCCEEDED', 'DEFERRED', 'FAILED')
                ORDER BY scheduled_for DESC, invocation_id DESC LIMIT 1
                """, (rs, row) -> execution(rs), job.id(), instanceId).stream().findFirst();
    }

    @Override
    public Optional<SchedulerDeliveryAttempt> latestDelivery(UUID invocationId) {
        return jdbc.query("""
                SELECT * FROM scheduler_delivery_attempts WHERE invocation_id = ?
                ORDER BY sent_at DESC, id DESC LIMIT 1
                """, (rs, row) -> delivery(rs), invocationId).stream().findFirst();
    }

    private Instant now() {
        // CURRENT_TIMESTAMP is fixed at transaction start, which is incorrect after lock waits.
        // H2 is the co-located standalone database; use the local wall clock there.
        if (dialect == RuntimePersistenceDialect.H2) {
            return Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        }
        return Objects.requireNonNull(jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class)).toInstant();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static OffsetDateTime timestamp(Instant value) {
        return Objects.requireNonNull(value).atOffset(ZoneOffset.UTC);
    }

    private String encode(SchedulerJobResult.Summary summary) {
        try {
            return mapper.writeValueAsString(summary);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode scheduler result", e);
        }
    }

    private SchedulerJobResult.Summary decode(String summary) {
        try {
            return mapper.readValue(summary, SchedulerJobResult.Summary.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot decode scheduler result", e);
        }
    }

    private <T> T inJournal(Supplier<T> operation) {
        return Objects.requireNonNull(journalTransaction.execute(status -> operation.get()));
    }

    private static void requirePositive(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("Scheduler lease duration must be positive");
        }
    }
}
