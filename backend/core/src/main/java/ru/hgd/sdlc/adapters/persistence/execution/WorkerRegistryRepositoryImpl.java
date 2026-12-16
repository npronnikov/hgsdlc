package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Repository("workerRegistryRepositoryImpl")
public class WorkerRegistryRepositoryImpl implements WorkerRegistryRepository {
    // A fatal UNREACHABLE differs from a missed heartbeat. Replacement clears incarnation diagnostics.
    private static final String QUARANTINE_MARKER = "{\"schema_version\":1,\"worker_quarantined\":true}";
    private static final String ASSIGNABLE = """
            state = 'READY' AND capacity > 0
                AND execution_profile_key = :profile AND settings_applied_revision = :revision
                AND last_heartbeat_at > %s
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;
    private final Supplier<Duration> heartbeatTimeout;

    public WorkerRegistryRepositoryImpl(NamedParameterJdbcTemplate jdbc) {
        this(jdbc, () -> WorkerScheduleTimers.DEFAULT_HEARTBEAT_STALE_AFTER);
    }

    @Autowired
    public WorkerRegistryRepositoryImpl(NamedParameterJdbcTemplate jdbc, SettingsRepository settings) {
        this(jdbc, () -> WorkerScheduleTimers.heartbeatStaleAfter(settings::findById));
    }

    private WorkerRegistryRepositoryImpl(NamedParameterJdbcTemplate jdbc, Supplier<Duration> heartbeatTimeout) {
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
        this.heartbeatTimeout = heartbeatTimeout;
    }

    @Override
    public List<Route> findRoutes() {
        return jdbc.query("""
                SELECT worker_id, incarnation_id, endpoint_uri, %s AS state
                FROM run_workers WHERE worker_id <> :archive
                """.formatted(effectiveState()), Map.of("archive", LEGACY_HISTORY_OWNER,
                        "timeoutMillis", timeoutMillis(heartbeatTimeout.get())),
                (row, index) -> new Route(
                        new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)),
                        URI.create(row.getString("endpoint_uri")), State.valueOf(row.getString("state"))));
    }

    @Override
    public boolean insertStarting(Registration registration) {
        String conflict = dialect == RuntimePersistenceDialect.H2
                ? "ON CONFLICT DO NOTHING" : "ON CONFLICT (worker_id) DO NOTHING";
        return jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key, workspace_binding_id)
                VALUES (:workerId, :incarnationId, :endpoint, 'STARTING', clock_timestamp(),
                    :capacity, :workspaceRoot, :profile, :workspaceBindingId)
                %s
                """.formatted(conflict), parameters(registration)) == 1;
    }

    @Override
    public boolean replaceStarting(Registration registration, UUID expectedIncarnationId) {
        return jdbc.update("""
                UPDATE run_workers SET incarnation_id = :incarnationId, endpoint_uri = :endpoint,
                    state = 'STARTING', last_heartbeat_at = clock_timestamp(), capacity = :capacity,
                    execution_profile_key = :profile, settings_applied_revision = -1, settings_apply_json = NULL,
                    schedule_leader = false, recovery_problem_json = NULL,
                    operator_shutdown_requested_at = CASE WHEN operator_shutdown_completed_at IS NULL
                        THEN operator_shutdown_requested_at END,
                    operator_shutdown_requested_by = CASE WHEN operator_shutdown_completed_at IS NULL
                        THEN operator_shutdown_requested_by END,
                    operator_shutdown_completed_at = NULL, platform_shutdown_started_at = NULL
                WHERE worker_id = :workerId AND incarnation_id = :expectedIncarnationId
                    AND incarnation_id <> :incarnationId AND workspace_root = :workspaceRoot
                    AND workspace_binding_id IS NOT DISTINCT FROM :workspaceBindingId
                """, parameters(registration).addValue("expectedIncarnationId", expectedIncarnationId)) == 1;
    }

    @Override
    public boolean recordSettingsApplied(Identity identity, long revision, int capacity) {
        String applied = dialect == RuntimePersistenceDialect.H2
                ? """
                    CAST(JSON_OBJECT('schema_version' VALUE 1, 'revision' VALUE CAST(:revision AS bigint),
                        'applied_at' VALUE clock_timestamp()) AS VARCHAR)
                    """
                : """
                    jsonb_build_object('schema_version', 1, 'revision', CAST(:revision AS bigint),
                        'applied_at', clock_timestamp())::text
                    """;
        return jdbc.update("""
                UPDATE run_workers SET settings_applied_revision = :revision, capacity = :capacity,
                    settings_apply_json = %s
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND settings_applied_revision < :revision
                """.formatted(applied),
                parameters(identity).addValue("revision", revision).addValue("capacity", capacity)) == 1;
    }

    @Override
    public boolean recordSettingsApplyFailure(Identity identity, long revision) {
        String failed = dialect == RuntimePersistenceDialect.H2
                ? """
                    CAST(JSON_OBJECT('schema_version' VALUE 1, 'revision' VALUE CAST(:revision AS bigint),
                        'failed_at' VALUE clock_timestamp(), 'error' VALUE 'SETTINGS_APPLY_FAILED') AS VARCHAR)
                    """
                : """
                    jsonb_build_object('schema_version', 1, 'revision', CAST(:revision AS bigint),
                        'failed_at', clock_timestamp(), 'error', 'SETTINGS_APPLY_FAILED')::text
                    """;
        return jdbc.update("""
                UPDATE run_workers SET settings_apply_json = %s
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND settings_applied_revision < :revision
                """.formatted(failed), parameters(identity).addValue("revision", revision)) == 1;
    }

    @Override
    public boolean markReady(Identity identity, long revision) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'READY', last_heartbeat_at = clock_timestamp()
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND state = 'STARTING'
                    AND operator_shutdown_requested_at IS NULL
                    AND settings_applied_revision = :revision AND settings_applied_revision >= 0
                """, parameters(identity).addValue("revision", revision)) == 1;
    }

    @Override
    public boolean heartbeat(Identity identity, int capacity) {
        return jdbc.update("""
                UPDATE run_workers SET last_heartbeat_at = clock_timestamp(), capacity = :capacity,
                    state = CASE WHEN state = 'UNREACHABLE' THEN 'READY' ELSE state END
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND operator_shutdown_completed_at IS NULL
                """, parameters(identity).addValue("capacity", capacity)) == 1;
    }

    @Override
    public boolean quarantine(Identity identity) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'UNREACHABLE', capacity = 0, settings_apply_json = :quarantineMarker,
                    schedule_leader = false
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                """, parameters(identity)) == 1;
    }

    @Override
    public boolean beginDrain(Identity identity) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'DRAINING', schedule_leader = false,
                    platform_shutdown_started_at = COALESCE(platform_shutdown_started_at, clock_timestamp())
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND state IN ('READY', 'DRAINING', 'UNREACHABLE') AND operator_shutdown_requested_at IS NULL
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                """, parameters(identity)) == 1;
    }

    @Override
    public boolean beginOperatorDrain(Identity identity) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'DRAINING', schedule_leader = false
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND %s IN ('READY', 'DRAINING')
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND operator_shutdown_completed_at IS NULL
                """.formatted(effectiveState()),
                parameters(identity).addValue("timeoutMillis", timeoutMillis(heartbeatTimeout.get()))) == 1;
    }

    @Override
    public boolean requestOperatorShutdown(Identity identity, String actorId, Duration freshness) {
        int updated = jdbc.update("""
                UPDATE run_workers
                SET state = 'DRAINING', schedule_leader = false,
                    operator_shutdown_requested_at = clock_timestamp(), operator_shutdown_requested_by = :actorId
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND state IN ('READY', 'DRAINING') AND operator_shutdown_requested_at IS NULL
                    AND platform_shutdown_started_at IS NULL
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND last_heartbeat_at > %s
                """.formatted(heartbeatCutoff("clock_timestamp()")),
                parameters(identity).addValue("actorId", actorId).addValue("timeoutMillis", timeoutMillis(freshness)));
        return updated == 1 || findOperatorShutdown(identity).isPresent();
    }

    @Override
    public Optional<OperatorShutdown> findOperatorShutdown(Identity identity) {
        return jdbc.query("""
                SELECT operator_shutdown_requested_by, operator_shutdown_requested_at, operator_shutdown_completed_at
                FROM run_workers WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND operator_shutdown_requested_at IS NOT NULL
                """, parameters(identity), (row, index) -> {
            var completed = row.getObject("operator_shutdown_completed_at", OffsetDateTime.class);
            return new OperatorShutdown(row.getString("operator_shutdown_requested_by"),
                    row.getObject("operator_shutdown_requested_at", OffsetDateTime.class).toInstant(),
                    completed == null ? null : completed.toInstant());
        }).stream().findFirst();
    }

    @Override
    public Optional<Recovery> findRecovery(Identity identity, Duration freshness) {
        String heartbeatFresh = freshness.isZero() ? "FALSE"
                : "last_heartbeat_at > " + heartbeatCutoff("statement_timestamp()");
        return jdbc.query("""
                SELECT CASE WHEN state = 'STARTING' THEN recovery_problem_json END AS recovery_problem_json,
                    recovery_confirmations_json, %s AS heartbeat_fresh
                FROM run_workers WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                """.formatted(heartbeatFresh), parameters(identity).addValue("timeoutMillis",
                freshness.isZero() ? 0L : timeoutMillis(freshness)), (row, index) -> new Recovery(
                        WorkerRecoveryJson.problem(row.getString("recovery_problem_json")),
                        List.copyOf(WorkerRecoveryJson.confirmations(row.getString("recovery_confirmations_json")).values()),
                        row.getBoolean("heartbeat_fresh"))).stream().findFirst();
    }

    @Override
    public boolean updateRecoveryProblem(Identity identity, RecoveryProblem problem) {
        return jdbc.update("""
                UPDATE run_workers SET recovery_problem_json = :problem
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND state = 'STARTING'
                """, parameters(identity).addValue("problem", WorkerRecoveryJson.write(problem), java.sql.Types.VARCHAR)) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public Optional<RecoveryConfirmation> confirmRecovery(Identity identity, UUID predecessorIncarnationId,
            String comment, String actorId, String actorName, Duration freshness) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Worker recovery confirmation requires a transaction");
        }
        var current = jdbc.query("""
                SELECT incarnation_id, state, last_heartbeat_at, workspace_binding_id,
                    recovery_problem_json, recovery_confirmations_json
                FROM run_workers WHERE worker_id = :workerId FOR UPDATE
                """, parameters(identity), (row, index) -> new LockedRecovery(
                        row.getObject("incarnation_id", UUID.class), State.valueOf(row.getString("state")),
                        row.getObject("last_heartbeat_at", OffsetDateTime.class).toInstant(),
                        row.getObject("workspace_binding_id", UUID.class), row.getString("recovery_problem_json"),
                        WorkerRecoveryJson.confirmations(row.getString("recovery_confirmations_json"))))
                .stream().findFirst().orElse(null);
        if (current == null || current.workspaceBindingId() == null) {
            return Optional.empty();
        }

        var existing = current.confirmations().get(predecessorIncarnationId);
        if (existing != null && existing.workspaceBindingId().equals(current.workspaceBindingId())) {
            if (existing.requestingIncarnationId().equals(identity.incarnationId())
                    && existing.actorId().equals(actorId) && existing.comment().equals(comment)) {
                return Optional.of(existing);
            }
            return Optional.empty();
        }
        if (current.state() != State.STARTING || !current.incarnationId().equals(identity.incarnationId())
                || current.incarnationId().equals(predecessorIncarnationId)) {
            return Optional.empty();
        }

        var problem = WorkerRecoveryJson.problem(current.problemJson());
        if (problem == null || !problem.confirmablePredecessors().contains(predecessorIncarnationId)) {
            return Optional.empty();
        }
        // Read the clock after acquiring the lock so waiting for another writer cannot extend freshness.
        var now = Objects.requireNonNull(jdbc.getJdbcTemplate().queryForObject("SELECT clock_timestamp()",
                OffsetDateTime.class)).toInstant();
        if (!current.lastHeartbeatAt().isAfter(now.minusMillis(timeoutMillis(freshness)))) {
            return Optional.empty();
        }

        var confirmation = new RecoveryConfirmation(predecessorIncarnationId, problem.volumeId(),
                current.workspaceBindingId(), identity.incarnationId(), comment, actorId, actorName, now);
        var retained = new LinkedHashMap<UUID, RecoveryConfirmation>();
        current.confirmations().forEach((predecessor, previous) -> {
            if (problem.predecessors().contains(predecessor) && problem.volumeId().equals(previous.volumeId())
                    && current.workspaceBindingId().equals(previous.workspaceBindingId())) {
                retained.put(predecessor, previous);
            }
        });
        retained.put(predecessorIncarnationId, confirmation);
        jdbc.update("""
                UPDATE run_workers SET recovery_confirmations_json = :confirmations WHERE worker_id = :workerId
                """, parameters(identity).addValue("confirmations", WorkerRecoveryJson.write(retained)));
        return Optional.of(confirmation);
    }

    private record LockedRecovery(UUID incarnationId, State state, Instant lastHeartbeatAt, UUID workspaceBindingId,
                                  String problemJson, Map<UUID, RecoveryConfirmation> confirmations) {}

    @Override
    public boolean beginOperatorShutdown(Identity identity) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'DRAINING', schedule_leader = false
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND state IN ('STARTING', 'DRAINING')
                    AND operator_shutdown_requested_at IS NOT NULL AND operator_shutdown_completed_at IS NULL
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                """, parameters(identity)) == 1;
    }

    @Override
    public boolean lockOperatorShutdown(Identity identity) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Operator shutdown check requires a transaction");
        }
        return !jdbc.queryForList("""
                SELECT worker_id FROM run_workers
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND state = 'DRAINING'
                    AND operator_shutdown_requested_at IS NOT NULL AND operator_shutdown_completed_at IS NULL
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                FOR UPDATE
                """, parameters(identity), String.class).isEmpty();
    }

    @Override
    public boolean completeOperatorShutdown(Identity identity) {
        return jdbc.update("""
                UPDATE run_workers SET state = 'UNREACHABLE', capacity = 0, schedule_leader = false,
                    operator_shutdown_completed_at = clock_timestamp()
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND state = 'DRAINING'
                    AND operator_shutdown_requested_at IS NOT NULL AND operator_shutdown_completed_at IS NULL
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                """, parameters(identity)) == 1;
    }

    @Override
    public boolean lockCurrentIncarnation(Identity identity) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Incarnation check requires a transaction");
        }
        return !jdbc.queryForList("""
                SELECT worker_id FROM run_workers
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND operator_shutdown_completed_at IS NULL
                %s
                """.formatted(dialect.shareLock()), parameters(identity), String.class).isEmpty();
    }

    @Override
    public boolean lockReadyIncarnations(Set<Identity> identities) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Incarnation check requires a transaction");
        }
        if (identities.isEmpty()) {
            return true;
        }
        var workers = identities.stream().map(Identity::workerId).distinct().toList();
        var locked = jdbc.query("""
                SELECT worker_id, incarnation_id FROM run_workers
                WHERE worker_id IN (:workers) AND state = 'READY'
                    AND settings_apply_json IS DISTINCT FROM :quarantineMarker
                    AND last_heartbeat_at > %s
                ORDER BY worker_id %s
                """.formatted(heartbeatCutoff("clock_timestamp()"), dialect.shareLock()),
                Map.of("workers", workers, "quarantineMarker", QUARANTINE_MARKER,
                        "timeoutMillis", timeoutMillis(heartbeatTimeout.get())),
                (row, index) -> new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)));
        return Set.copyOf(locked).equals(identities);
    }

    @Override
    public List<Identity> findAssignableWorkers(String executionProfileKey, long settingsRevision, Duration timeout) {
        return jdbc.query("""
                SELECT worker_id, incarnation_id FROM run_workers
                WHERE %s
                ORDER BY worker_id
                """.formatted(ASSIGNABLE.formatted(heartbeatCutoff("clock_timestamp()"))),
                Map.of("profile", executionProfileKey, "revision", settingsRevision,
                        "timeoutMillis", timeoutMillis(timeout)),
                (row, index) -> new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)));
    }

    @Override
    public boolean lockAssignableWorker(Identity candidate, String executionProfileKey, long settingsRevision,
            Duration timeout) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Worker placement requires a transaction");
        }
        var parameters = parameters(candidate).addValue("profile", executionProfileKey)
                .addValue("revision", settingsRevision).addValue("timeoutMillis", timeoutMillis(timeout));
        return Boolean.TRUE.equals(jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection -> {
            var beforeLock = connection.setSavepoint();
            boolean eligible = lockCurrentIncarnation(candidate) && Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM run_workers
                        WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND %s)
                    """.formatted(ASSIGNABLE.formatted(heartbeatCutoff("clock_timestamp()"))), parameters, Boolean.class));
            if (!eligible) {
                // Release a rejected row before trying another candidate in queue order.
                connection.rollback(beforeLock);
            }
            connection.releaseSavepoint(beforeLock);
            return eligible;
        }));
    }

    @Override
    public boolean electScheduleLeader(Identity identity, Duration timeout) {
        lockScheduleLeadership();
        var lockedIds = lockWorkersInOrder();
        if (lockedIds.isEmpty()) {
            return false;
        }
        // Re-read time and eligibility after acquiring the registry locks.
        var candidates = jdbc.query("""
                SELECT worker_id, incarnation_id, schedule_leader FROM run_workers
                WHERE worker_id IN (:lockedIds) AND state = 'READY'
                    AND last_heartbeat_at > %s
                ORDER BY schedule_leader DESC, worker_id
                """.formatted(heartbeatCutoff("statement_timestamp()")),
                Map.of("lockedIds", lockedIds, "timeoutMillis", timeoutMillis(timeout)), (row, index) ->
                        new ScheduleCandidate(new Identity(row.getString("worker_id"),
                                row.getObject("incarnation_id", UUID.class)), row.getBoolean("schedule_leader")));
        if (candidates.stream().noneMatch(candidate -> candidate.identity().equals(identity))) {
            return false;
        }
        var leader = candidates.getFirst();
        if (!leader.incumbent()) {
            jdbc.update("UPDATE run_workers SET schedule_leader = false WHERE schedule_leader", Map.of());
            jdbc.update("""
                    UPDATE run_workers SET schedule_leader = true
                    WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                    """, parameters(leader.identity()));
        }
        return leader.identity().equals(identity);
    }

    @Override
    public boolean lockScheduleLeader(Identity identity, Duration timeout) {
        lockScheduleLeadership();
        return lockCurrentIncarnation(identity) && isCurrentScheduleLeader(identity, timeout);
    }

    @Override
    public boolean isCurrentScheduleLeader(Identity identity, Duration timeout) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM run_workers
                    WHERE worker_id = :workerId AND incarnation_id = :incarnationId
                        AND state = 'READY' AND schedule_leader
                        AND last_heartbeat_at > %s)
                """.formatted(heartbeatCutoff("clock_timestamp()")),
                parameters(identity).addValue("timeoutMillis", timeoutMillis(timeout)), Boolean.class));
    }

    @Override
    public void lockScheduleLeadership() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Schedule leadership requires a transaction");
        }
        lockRegistry(jdbc, dialect, RegistryLock.SCHEDULE_LEADER);
    }

    enum RegistryLock {
        SCHEDULE_LEADER(0x484753444C43534CL), CATALOG_OWNER(0x484753444C434154L);

        private final long postgresId;

        RegistryLock(long postgresId) {
            this.postgresId = postgresId;
        }
    }

    static void lockRegistry(NamedParameterJdbcTemplate jdbc, RuntimePersistenceDialect dialect, RegistryLock lock) {
        if (dialect == RuntimePersistenceDialect.H2) {
            jdbc.queryForObject("SELECT lock_name FROM worker_runtime_locks WHERE lock_name = :name FOR UPDATE",
                    Map.of("name", lock.name()), String.class);
        } else {
            jdbc.query("SELECT pg_advisory_xact_lock(:lockId)", Map.of("lockId", lock.postgresId), row -> {});
        }
    }

    private List<String> lockWorkersInOrder() {
        return jdbc.queryForList("""
                SELECT worker_id FROM run_workers ORDER BY worker_id FOR UPDATE
                """, Map.of(), String.class);
    }

    private record ScheduleCandidate(Identity identity, boolean incumbent) {}

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void claimCatalogOwner(Identity identity) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Catalog ownership requires a transaction");
        }
        // A separate statement observes the preceding claimant's commit after taking this lock.
        lockRegistry(jdbc, dialect, RegistryLock.CATALOG_OWNER);
        jdbc.update("""
                UPDATE run_workers SET catalog_owner = true
                WHERE worker_id = :workerId AND incarnation_id = :incarnationId AND state = 'READY'
                    AND NOT EXISTS (SELECT 1 FROM run_workers WHERE catalog_owner)
                """, parameters(identity));
    }

    @Override
    public Optional<Registration> findReadyCatalogOwner(Duration timeout) {
        return jdbc.query("""
                SELECT worker_id, incarnation_id, endpoint_uri, workspace_root, execution_profile_key, capacity, workspace_binding_id
                FROM run_workers WHERE catalog_owner AND state = 'READY' AND last_heartbeat_at > %s
                """.formatted(heartbeatCutoff("clock_timestamp()")),
                Map.of("timeoutMillis", timeoutMillis(timeout)), (row, index) -> new Registration(
                new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)),
                URI.create(row.getString("endpoint_uri")), row.getString("workspace_root"),
                row.getString("execution_profile_key"), row.getInt("capacity"),
                row.getObject("workspace_binding_id", UUID.class))).stream().findFirst();
    }

    @Override
    public List<Route> findReadyModelCatalogWorkers(String executionProfileKey, long settingsRevision, Duration timeout) {
        return jdbc.query("""
                SELECT worker_id, incarnation_id, endpoint_uri FROM run_workers
                WHERE state = 'READY' AND capacity > 0 AND execution_profile_key = :profile
                  AND settings_applied_revision = :revision AND last_heartbeat_at > %s
                ORDER BY worker_id
                """.formatted(heartbeatCutoff("clock_timestamp()")),
                Map.of("profile", executionProfileKey, "revision", settingsRevision, "timeoutMillis", timeoutMillis(timeout)),
                (row, index) -> new Route(new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class)),
                        URI.create(row.getString("endpoint_uri")), State.READY));
    }

    private String heartbeatCutoff(String postgresClock) {
        return heartbeatCutoff(dialect, postgresClock);
    }

    static String heartbeatCutoff(RuntimePersistenceDialect dialect, String postgresClock) {
        return dialect == RuntimePersistenceDialect.H2
                ? "DATEADD('MILLISECOND', -CAST(:timeoutMillis AS bigint), clock_timestamp())"
                : postgresClock + " - (:timeoutMillis * interval '1 millisecond')";
    }

    private String effectiveState() {
        return "CASE WHEN state = 'READY' AND last_heartbeat_at <= "
                + heartbeatCutoff("clock_timestamp()") + " THEN 'UNREACHABLE' ELSE state END";
    }

    @Override
    public Optional<Entry> findByWorkerId(String workerId) {
        return jdbc.query("""
                SELECT worker_id, incarnation_id, endpoint_uri, workspace_root, execution_profile_key,
                    capacity, %s AS state, last_heartbeat_at, settings_applied_revision, schedule_leader,
                    catalog_owner, settings_apply_json, workspace_binding_id
                FROM run_workers WHERE worker_id = :workerId
                """.formatted(effectiveState()), Map.of("workerId", workerId, "timeoutMillis", timeoutMillis(heartbeatTimeout.get())),
                (row, index) -> {
            var identity = new Identity(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class));
            var registration = new Registration(identity, URI.create(row.getString("endpoint_uri")),
                    row.getString("workspace_root"), row.getString("execution_profile_key"), row.getInt("capacity"),
                    row.getObject("workspace_binding_id", UUID.class));
            var state = State.valueOf(row.getString("state"));
            return new Entry(registration, state,
                    row.getObject("last_heartbeat_at", OffsetDateTime.class).toInstant(),
                    row.getLong("settings_applied_revision"), state == State.READY && row.getBoolean("schedule_leader"),
                    row.getBoolean("catalog_owner"), row.getString("settings_apply_json"));
        }).stream().findFirst();
    }

    private long timeoutMillis(Duration timeout) {
        long millis = timeout.toMillis();
        if (millis <= 0) {
            throw new IllegalArgumentException("worker heartbeat timeout must be at least one millisecond");
        }
        return millis;
    }

    private MapSqlParameterSource parameters(Registration registration) {
        return parameters(registration.identity())
                .addValue("endpoint", registration.endpoint().toString())
                .addValue("workspaceRoot", registration.workspaceRoot())
                .addValue("profile", registration.executionProfileKey())
                .addValue("capacity", registration.capacity())
                .addValue("workspaceBindingId", registration.workspaceBindingId(), java.sql.Types.OTHER);
    }

    private MapSqlParameterSource parameters(Identity identity) {
        return new MapSqlParameterSource("workerId", identity.workerId())
                .addValue("incarnationId", identity.incarnationId())
                .addValue("quarantineMarker", QUARANTINE_MARKER);
    }
}
