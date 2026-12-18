package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Repository("runWorkerQueueRepositoryImpl")
public class RunWorkerQueueRepositoryImpl implements RunWorkerQueueRepository {
    private static final String ACTIVE_RUNS = RunStatus.activeStatuses().stream()
            .map(status -> "'" + status.name() + "'")
            .collect(Collectors.joining(", ", "r.status IN (", ")"));

    private static final String READY = """
            cleared_at IS NULL
            AND ((status = 'CREATED' AND
                    (NOT :benchmarkOwnerPreparation OR launch_source IS DISTINCT FROM 'BENCHMARK'))
                OR status = 'QUEUED'
                OR (status = 'WAITING_PUBLISH' AND publish_status = 'PENDING'))
            """;

    private static final String CURRENT_ATTEMPT = """
            (SELECT e.id FROM node_executions e
             WHERE e.run_id = r.id AND e.node_id = r.current_node_id
             ORDER BY e.attempt_no DESC, e.id DESC
             LIMIT 1)
            """;

    private static final String CURRENT_EXTERNAL_GATE = """
            r.status = 'WAITING_EXTERNAL_GATE' AND r.cleared_at IS NULL AND EXISTS (
                SELECT 1 FROM external_gate_execution g
                WHERE g.run_id = r.id AND g.node_id = r.current_node_id
                  AND g.debug_continuation_epoch = r.debug_continuation_epoch
                  AND g.node_execution_id = %s
                  AND (%s)
            )
            """;

    private static final String EXTERNAL_GATE_READY = CURRENT_EXTERNAL_GATE.formatted(CURRENT_ATTEMPT, """
                    (g.callback_result_json IS NOT NULL AND g.terminal_exchange_id IS NOT NULL
                        AND g.status IN ('DISPATCH_PENDING', 'DISPATCHING', 'WAITING', 'DELIVERY_UNKNOWN', 'RESOLVING'))
                    OR (g.callback_result_json IS NULL AND (
                        (g.status = 'DISPATCH_PENDING'
                            AND (g.next_dispatch_at IS NULL OR g.next_dispatch_at <= clock_timestamp()))
                        OR g.status = 'DISPATCHING'
                        OR (g.status IN ('DISPATCH_PENDING', 'WAITING', 'DELIVERY_UNKNOWN')
                            AND g.deadline_at <= clock_timestamp())
                    ))
            """);

    private static final String EXTERNAL_GATE_POLL_READY = CURRENT_EXTERNAL_GATE.formatted(CURRENT_ATTEMPT, """
            g.status = 'WAITING' AND g.completion_mode = 'POLLING'
                AND g.callback_result_json IS NULL
                AND g.next_poll_at <= clock_timestamp() AND g.deadline_at > clock_timestamp()
            """);

    private final NamedParameterJdbcTemplate jdbc;
    private final WorkerRegistryRepository registry;
    private final boolean schemaV2Enabled;
    private final String readyOrDraining;
    private final Supplier<Duration> heartbeatTimeout;

    public RunWorkerQueueRepositoryImpl(NamedParameterJdbcTemplate jdbc, WorkerRegistryRepository registry) {
        this(jdbc, registry, false);
    }

    public RunWorkerQueueRepositoryImpl(NamedParameterJdbcTemplate jdbc, WorkerRegistryRepository registry,
            boolean schemaV2Enabled) {
        this(jdbc, registry, schemaV2Enabled, () -> WorkerScheduleTimers.DEFAULT_HEARTBEAT_STALE_AFTER);
    }

    @Autowired
    public RunWorkerQueueRepositoryImpl(NamedParameterJdbcTemplate jdbc, WorkerRegistryRepository registry,
            @Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2Enabled, WorkerSettingQueries settings) {
        this(jdbc, registry, schemaV2Enabled, () -> WorkerScheduleTimers.heartbeatStaleAfter(settings::findById));
    }

    private RunWorkerQueueRepositoryImpl(NamedParameterJdbcTemplate jdbc, WorkerRegistryRepository registry,
            boolean schemaV2Enabled, Supplier<Duration> heartbeatTimeout) {
        this.jdbc = jdbc;
        this.registry = registry;
        this.schemaV2Enabled = schemaV2Enabled;
        this.heartbeatTimeout = heartbeatTimeout;
        var dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
        readyOrDraining = "(w.state = 'DRAINING' OR (w.state = 'READY' AND w.last_heartbeat_at > "
                + WorkerRegistryRepositoryImpl.heartbeatCutoff(dialect, "clock_timestamp()") + "))";
    }

    @Override
    public Optional<String> findOwner(UUID runId) {
        return jdbc.queryForList("SELECT worker_id FROM runs WHERE id = :id AND worker_id IS NOT NULL",
                        Map.of("id", runId), String.class)
                .stream().findFirst();
    }

    @Override
    public Optional<OwnedRun> findOwnedRun(Identity owner, UUID runId) {
        return findOwnedRun(owner, runId, false);
    }

    @Override
    public Optional<DispatchableRun> findDispatchable(Identity owner, UUID runId) {
        return findOwnedRun(owner, runId, true)
                .map(owned -> new DispatchableRun(owned.fence(), DispatchableRun.Stage.valueOf(owned.status().name())));
    }

    private Optional<OwnedRun> findOwnedRun(Identity owner, UUID runId, boolean dispatchOnly) {
        return jdbc.query("""
                SELECT r.resource_version, r.current_node_id, r.status, %s AS attempt_id
                FROM runs r
                JOIN run_workers w ON w.worker_id = r.worker_id
                WHERE r.id = :runId AND r.worker_id = :workerId AND w.incarnation_id = :incarnationId
                    AND %s
                    AND (NOT :dispatchOnly OR r.status = 'STOPPING'
                        OR (w.operator_shutdown_requested_at IS NULL AND (%s)))
                """.formatted(CURRENT_ATTEMPT, readyOrDraining, dispatchReady()),
                Map.of("runId", runId, "workerId", owner.workerId(), "incarnationId", owner.incarnationId(),
                        "dispatchOnly", dispatchOnly, "benchmarkOwnerPreparation", schemaV2Enabled,
                        "timeoutMillis", heartbeatTimeout.get().toMillis()),
                (row, index) -> new OwnedRun(
                        new RunWork(runId, owner.workerId(), owner.incarnationId(), row.getLong("resource_version"),
                                row.getString("current_node_id"), row.getObject("attempt_id", UUID.class)),
                        RunStatus.valueOf(row.getString("status")))).stream().findFirst();
    }

    @Override
    public boolean lockForTransition(RunWork fence, RunStatus expectedStatus) {
        return lockForTransition(fence, expectedStatus, false);
    }

    @Override
    public boolean lockForStartupTransition(RunWork fence, RunStatus expectedStatus) {
        return lockForTransition(fence, expectedStatus, true);
    }

    private boolean lockForTransition(RunWork fence, RunStatus expectedStatus, boolean startup) {
        var parameters = new MapSqlParameterSource("runId", fence.runId())
                .addValue("workerId", fence.workerId())
                .addValue("version", fence.resourceVersion())
                .addValue("status", expectedStatus.name())
                .addValue("nodeId", fence.nodeId());
        var scheduleIds = jdbc.queryForList(
                "SELECT schedule_id FROM runs WHERE id = :runId", parameters, UUID.class);
        if (!registry.lockCurrentIncarnation(new Identity(fence.workerId(), fence.incarnationId()))
                || scheduleIds.isEmpty()) {
            return false;
        }
        if (startup && registry.findByWorkerId(fence.workerId()).filter(entry -> entry.state() == State.STARTING).isEmpty()) {
            return false;
        }
        UUID scheduleId = scheduleIds.getFirst();
        if (scheduleId != null) {
            parameters.addValue("scheduleId", scheduleId);
            jdbc.queryForList("SELECT id FROM run_schedules WHERE id = :scheduleId FOR UPDATE", parameters, UUID.class);
        }
        parameters.addValue("scheduleId", scheduleId, java.sql.Types.OTHER);
        var locked = jdbc.queryForList("""
                SELECT id FROM runs
                WHERE id = :runId AND worker_id = :workerId AND resource_version = :version
                    AND status = :status AND current_node_id IS NOT DISTINCT FROM :nodeId
                    AND schedule_id IS NOT DISTINCT FROM :scheduleId
                FOR UPDATE
                """, parameters, UUID.class);
        if (locked.isEmpty()) {
            return false;
        }
        // Read after acquiring the Run lock so a concurrent commit cannot leave an older attempt in view.
        UUID attempt = jdbc.queryForObject("SELECT " + CURRENT_ATTEMPT + " FROM runs r WHERE r.id = :runId",
                parameters, UUID.class);
        return Objects.equals(attempt, fence.attemptId());
    }

    @Override
    public List<OwnedRun> findInterruptedRuns(Identity owner, UUID afterRunId, int limit) {
        return findWorkerRuns(owner, State.STARTING, afterRunId, limit, """
                (r.status IN ('RUNNING', 'STOPPING', 'WAITING_PUBLISH')
                    OR (r.status = 'FAILED' AND r.external_gate_retry_reserved_at IS NOT NULL))
                """);
    }

    @Override
    public List<OwnedRun> findInterruptedDebugRestores(Identity owner, UUID afterRunId, int limit) {
        return findWorkerRuns(owner, State.STARTING, afterRunId, limit, """
                r.status IN ('FAILED', 'CRASHED', 'CANCELLED') AND EXISTS (
                    SELECT 1 FROM debug_continuations d WHERE d.run_id = r.id AND d.status = 'RESTORING'
                )
                """);
    }

    @Override
    public List<OwnedRun> findShutdownRuns(Identity owner, UUID afterRunId, int limit) {
        return findWorkerRuns(owner, State.DRAINING, afterRunId, limit, "r.status = 'RUNNING'");
    }

    @Override
    public List<OwnedRun> findOperatorShutdownRuns(Identity owner, UUID afterRunId, int limit) {
        return findWorkerRuns(owner, State.DRAINING, afterRunId, limit, ACTIVE_RUNS);
    }

    private List<OwnedRun> findWorkerRuns(Identity owner, State state, UUID afterRunId, int limit,
            String candidates) {
        var parameters = new MapSqlParameterSource("workerId", owner.workerId())
                .addValue("incarnationId", owner.incarnationId())
                .addValue("afterRunId", afterRunId, java.sql.Types.OTHER)
                .addValue("state", state.name())
                .addValue("limit", limit);
        return jdbc.query("""
                SELECT r.id, r.resource_version, r.current_node_id, r.status, %s AS attempt_id
                FROM runs r
                JOIN run_workers w ON w.worker_id = r.worker_id
                WHERE r.worker_id = :workerId AND w.incarnation_id = :incarnationId AND w.state = :state
                  AND %s
                  AND (CAST(:afterRunId AS uuid) IS NULL OR r.id > :afterRunId)
                ORDER BY r.id
                LIMIT :limit
                """.formatted(CURRENT_ATTEMPT, candidates), parameters, (row, index) -> new OwnedRun(
                new RunWork(row.getObject("id", UUID.class), owner.workerId(), owner.incarnationId(),
                        row.getLong("resource_version"), row.getString("current_node_id"),
                        row.getObject("attempt_id", UUID.class)), RunStatus.valueOf(row.getString("status"))));
    }

    @Override
    public List<RunWork> findOwnedAwaitingMerge(Identity owner, UUID afterRunId, int limit) {
        return findOwnedAvailableRuns(owner, afterRunId, limit, "r.status = 'AWAITING_MERGE'");
    }

    @Override
    public List<RunWork> findOwnedDueExternalGatePolls(Identity owner, UUID afterRunId, int limit) {
        return schemaV2Enabled ? findOwnedAvailableRuns(owner, afterRunId, limit,
                "w.operator_shutdown_requested_at IS NULL AND " + EXTERNAL_GATE_POLL_READY) : List.of();
    }

    private List<RunWork> findOwnedAvailableRuns(Identity owner, UUID afterRunId, int limit, String candidates) {
        var parameters = new MapSqlParameterSource("workerId", owner.workerId())
                .addValue("incarnationId", owner.incarnationId())
                .addValue("afterRunId", afterRunId, java.sql.Types.OTHER)
                .addValue("timeoutMillis", heartbeatTimeout.get().toMillis())
                .addValue("limit", limit);
        return jdbc.query("""
                SELECT r.id, r.resource_version, r.current_node_id, %s AS attempt_id
                FROM runs r
                JOIN run_workers w ON w.worker_id = r.worker_id
                WHERE r.worker_id = :workerId AND w.incarnation_id = :incarnationId
                  AND %s AND (%s)
                  AND (CAST(:afterRunId AS uuid) IS NULL OR r.id > :afterRunId)
                ORDER BY r.id
                LIMIT :limit
                """.formatted(CURRENT_ATTEMPT, readyOrDraining, candidates), parameters, (row, index) -> new RunWork(
                row.getObject("id", UUID.class), owner.workerId(), owner.incarnationId(), row.getLong("resource_version"),
                row.getString("current_node_id"), row.getObject("attempt_id", UUID.class)));
    }

    @Override
    public List<DueRun> findDueOwned(String workerId, DueRun after, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Run queue page size must be positive");
        }
        var parameters = new MapSqlParameterSource("workerId", workerId).addValue("limit", limit)
                .addValue("benchmarkOwnerPreparation", schemaV2Enabled);
        String cursorFilter = "";
        if (after != null) {
            cursorFilter = "WHERE (priority, created_at, id) > (:afterPriority, :afterCreatedAt, :afterId)";
            parameters.addValue("afterPriority", after.priority())
                    .addValue("afterCreatedAt", after.createdAt().atOffset(ZoneOffset.UTC))
                    .addValue("afterId", after.runId());
        }
        return jdbc.query("""
                WITH due AS (
                    SELECT id, created_at, CASE
                        WHEN status = 'STOPPING' THEN 0
                        WHEN launch_source = 'BENCHMARK' THEN 2
                        ELSE 1
                    END AS priority
                    FROM runs r
                    WHERE worker_id = :workerId AND (status = 'STOPPING' OR (%s))
                )
                SELECT id, created_at, priority FROM due
                %s
                ORDER BY priority, created_at, id
                LIMIT :limit
                """.formatted(dispatchReady(), cursorFilter), parameters, (row, index) -> new DueRun(
                row.getObject("id", UUID.class), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getInt("priority")));
    }

    private String dispatchReady() {
        return schemaV2Enabled ? "(" + READY + ") OR (" + EXTERNAL_GATE_READY + ")" : READY;
    }

    @Override
    public Map<String, Long> countReadyByWorker(Collection<String> workerIds) {
        if (workerIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.query("""
                SELECT worker_id, count(*) AS ready_count
                FROM runs
                WHERE worker_id IN (:workerIds) AND %s
                GROUP BY worker_id
                """.formatted(READY), Map.of("workerIds", workerIds, "benchmarkOwnerPreparation", schemaV2Enabled),
                (row, index) -> Map.entry(row.getString("worker_id"), row.getLong("ready_count")))
                .stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
