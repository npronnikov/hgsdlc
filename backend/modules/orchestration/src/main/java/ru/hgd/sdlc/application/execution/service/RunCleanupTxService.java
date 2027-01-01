package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.event.WorkspaceCleanupQueued;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGatePurgeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.project.port.in.ProjectRuntimeUpdates;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import javax.sql.DataSource;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Deletes Run metadata and records durable workspace cleanup jobs in one transaction.
 */
@Service
@RequiredArgsConstructor
public class RunCleanupTxService {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher events;
    private final WorkspaceCleanupQueue queue;

    private final GateChatStore gateChatStore;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ProjectRuntimeUpdates projectRepository;
    private final ExternalGatePurgeRepository externalGatePurgeRepository;
    private final RunExternalGateBindingRepository externalGateBindingRepository;

    /**
     * All purge DB mutations in one commit: reference clears, chat, hooks, audits, rows.
     * Schedules/projects are (re)loaded INSIDE this transaction: they are independently
     * mutable (a schedule tick sets last_run_id in its own TX), and merging a snapshot
     * loaded outside would fail the whole purge on the @Version check — or worse, without
     * one, silently clobber a freshly written reference.
     */
    @Transactional
    public void purgeRunData(List<UUID> runIds, Instant now, boolean includeBenchmarkRuns, String actor) {
        purgeRunData(runIds, now, includeBenchmarkRuns, actor, null, null);
    }

    /** Joins the Scheduler's fenced transaction, and rechecks every candidate before mutation. */
    @Transactional
    public int purgeExpiredBatch(List<UUID> runIds, Instant now, Instant cutoff, UUID schedulerInvocationId) {
        return purgeRunData(runIds, now, false, "system", cutoff, schedulerInvocationId);
    }

    private int purgeRunData(List<UUID> runIds, Instant now, boolean includeBenchmarkRuns, String actor,
            Instant cutoff, UUID schedulerInvocationId) {
        boolean automatic = schedulerInvocationId != null;
        if (automatic) limitLockWait();
        Map<UUID, RunOwner> owners = runIds.isEmpty() ? Map.of() : lockOwnedPurgeScope(runIds, automatic);
        List<RunEntity> lockedRuns = new ArrayList<>();
        // Candidate discovery is outside this transaction. Lock and recheck before
        // deleting anything so a concurrent Retry reservation cannot be bypassed.
        for (UUID runId : runIds.stream().sorted().toList()) {
            var run = runRepository.findByIdForUpdate(runId).orElse(null);
            if (run == null || !isPurgeable(run)) {
                if (automatic) continue;
                throw new ConflictException("Run changed before purge: " + runId);
            }
            if (run.isBenchmarkProtected() && !includeBenchmarkRuns) {
                if (automatic) continue;
                throw new ConflictException("Protected benchmark Run requires explicit operator purge: " + runId);
            }
            if (automatic && !runRepository.findLastActivity(runId).isBefore(cutoff)) continue;
            lockedRuns.add(run);
        }
        if (!lockedRuns.isEmpty()) {
            Map<UUID, RunOwner> currentOwners = readOwners(runIds);
            Set<UUID> pinned = pinnedRuns(runIds);
            List<RunEntity> eligible = new ArrayList<>();
            for (RunEntity run : lockedRuns) {
                UUID runId = run.getId();
                if (owners.get(runId) == null || !owners.get(runId).equals(currentOwners.get(runId))) {
                    if (automatic) continue;
                    throw new ConflictException("Run ownership changed before purge: " + runId);
                }
                if (pinned.contains(runId)) {
                    if (automatic) continue;
                    throw new ConflictException("Run has a pending debug continuation or unresolved failure snapshot: " + runId);
                }
                queue.enqueue(owners.get(runId).workerId(), Kind.RUN, runId.toString(), storedWorkspacePath(run));
                eligible.add(run);
            }
            lockedRuns = eligible;
        }
        runIds = lockedRuns.stream().map(RunEntity::getId).toList();
        if (automatic && runIds.isEmpty()) return 0;
        List<UUID> gateIds = runIds.isEmpty() ? List.of()
                : gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds).stream()
                    .map(GateInstanceEntity::getId).toList();
        if (includeBenchmarkRuns) allowProtectedDeleteInCurrentPostgresTransaction();
        String idsJson = "[" + runIds.stream().map(id -> "\"" + id + "\"")
                .collect(Collectors.joining(",")) + "]";
        jdbcTemplate.update("""
                INSERT INTO run_purge_audit(id, actor, included_benchmark_runs, run_uuids_json, purged_at, scheduler_invocation_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), actor == null || actor.isBlank() ? "system" : actor,
                includeBenchmarkRuns, idsJson, java.sql.Timestamp.from(now), schedulerInvocationId);
        if (includeBenchmarkRuns) {
            for (UUID runId : runIds) {
                jdbcTemplate.update("""
                        UPDATE benchmark_basket_cases SET health_status='UNAVAILABLE',
                            health_reason='Source Run explicitly purged', checked_at=?
                        WHERE source_run_id=?
                        """, java.sql.Timestamp.from(now), runId);
                jdbcTemplate.update("""
                        UPDATE benchmark_run_cases SET availability_status='UNAVAILABLE',
                            health_reason='Source or candidate Run explicitly purged', health_checked_at=?
                        WHERE source_run_id=? OR candidate_run_id=?
                        """, java.sql.Timestamp.from(now), runId, runId);
            }
        }
        clearRunReferences(runIds, now);
        gateChatStore.deleteByRunIds(runIds);
        if (!gateIds.isEmpty()) {
            gateChatStore.deleteByGateIds(gateIds);
        }
        // run-hook tables (run_outbound_hook / run_inbound_hook / outbound_hook_record) need no
        // explicit delete here: their FKs to runs(id) are ON DELETE CASCADE (062-run-hooks.sql),
        // so deleteByIdIn below removes them at the DB level.
        auditEventRepository.deleteByRunIdIn(runIds);
        artifactVersionRepository.deleteByRunIdIn(runIds);
        // Bounded review FKs cascade from gate to cycles/comments, and from cycle to slots/comments.
        gateInstanceRepository.deleteByRunIdIn(runIds);
        externalGatePurgeRepository.purgeByRunIds(runIds);
        nodeExecutionRepository.deleteByRunIdIn(runIds);
        runRepositoryRepository.deleteByRunIdIn(runIds);
        runRepository.deleteByIdIn(runIds);
        externalGatePurgeRepository.finalizeDeletedAdapters();
        if (!runIds.isEmpty()) {
            events.publishEvent(new WorkspaceCleanupQueued(
                    lockedRuns.stream().map(run -> owners.get(run.getId()).workerId()).collect(Collectors.toSet())));
        }
        return runIds.size();
    }

    // The audit stores arrays of quoted UUIDs only. Sum their lengths in SQL without loading past batches.
    long countPurgedByInvocation(UUID invocationId) {
        return jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN run_uuids_json = '[]' THEN 0 ELSE
                    LENGTH(run_uuids_json) - LENGTH(REPLACE(run_uuids_json, ',', '')) + 1 END), 0)
                FROM run_purge_audit WHERE scheduler_invocation_id = ?
                """, Long.class, invocationId);
    }

    /** Keep recoverable CRASHED Runs and Runs with a reserved external gate Retry. */
    boolean isPurgeable(RunEntity run) {
        if (run.getExternalGateRetryReservedAt() != null) return false;
        RunStatus status = run.getStatus();
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.CANCELLED
                || (status == RunStatus.CRASHED
                    && (RunStartFailure.isNonRecoverable(run.getErrorCode())
                        || externalGateBindingRepository.existsByRunIdAndDeletedAdapter(run.getId())));
    }

    List<RunEntity> excludePinnedRuns(List<RunEntity> runs) {
        if (runs.isEmpty()) {
            return runs;
        }
        Set<UUID> pinned = pinnedRuns(runs.stream().map(RunEntity::getId).toList());
        return runs.stream().filter(run -> !pinned.contains(run.getId())).toList();
    }

    Path storedWorkspacePath(RunEntity run) {
        String stored = run.getWorkspaceRoot();
        // The same lookup is used for preview and for the mutation, when the registry row is locked.
        String registered = jdbcTemplate.queryForList("""
                SELECT w.workspace_root FROM run_workers w JOIN runs r ON w.worker_id = r.worker_id WHERE r.id = ?
                """, String.class, run.getId()).stream().findFirst().orElse(null);
        if (stored != null && !stored.isBlank() && registered != null && !registered.isBlank()) {
            try {
                Path path = Path.of(stored);
                Path registeredRoot = Path.of(registered);
                if (registeredRoot.isAbsolute() && registeredRoot.normalize().toString().equals(registered)
                        && path.isAbsolute() && path.normalize().toString().equals(stored)
                        && path.equals(RunWorkspaceRoot.resolve(registeredRoot, run.getId()))) {
                    return path;
                }
            } catch (InvalidPathException invalid) {
                throw new ConflictException("Invalid stored workspace for Run " + run.getId());
            }
        }
        throw new ConflictException("Stored workspace does not match owner registration for Run " + run.getId());
    }

    private Map<UUID, RunOwner> lockOwnedPurgeScope(List<UUID> runIds, boolean automatic) {
        Map<UUID, RunOwner> owners = readOwners(runIds);
        if (!automatic && !owners.keySet().containsAll(runIds)) {
            throw new ConflictException("Run changed before purge");
        }
        Map<String, List<UUID>> parameters = Map.of("runIds", runIds);
        NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        jdbc.queryForList("""
                SELECT id FROM projects WHERE last_run_id IN (:runIds)
                    OR id IN (SELECT project_id FROM runs WHERE id IN (:runIds))
                ORDER BY id FOR UPDATE
                """, parameters, UUID.class);
        if (!queue.lockOwners(owners.values().stream().map(RunOwner::workerId).distinct().toList())) {
            throw new ConflictException("Run owner registration changed before purge");
        }
        jdbc.queryForList("""
                SELECT id FROM run_schedules WHERE last_run_id IN (:runIds)
                    OR id IN (SELECT schedule_id FROM runs WHERE id IN (:runIds))
                ORDER BY id FOR UPDATE
                """, parameters, UUID.class);
        return owners;
    }

    private Map<UUID, RunOwner> readOwners(List<UUID> runIds) {
        return new NamedParameterJdbcTemplate(jdbcTemplate).query("""
                SELECT id, project_id, schedule_id, worker_id FROM runs WHERE id IN (:runIds)
                """, Map.of("runIds", runIds), (row, index) -> new RunOwner(row.getObject("id", UUID.class),
                row.getObject("project_id", UUID.class), row.getObject("schedule_id", UUID.class),
                row.getString("worker_id"))).stream().collect(Collectors.toMap(RunOwner::runId, owner -> owner));
    }

    private Set<UUID> pinnedRuns(List<UUID> runIds) {
        return Set.copyOf(new NamedParameterJdbcTemplate(jdbcTemplate).queryForList("""
                SELECT run_id FROM debug_continuations WHERE run_id IN (:runIds) AND status <> 'COMMITTED'
                UNION
                SELECT run_id FROM failure_snapshot_operations
                WHERE run_id IN (:runIds) AND has_unresolved_local_snapshot
                """, Map.of("runIds", runIds), UUID.class));
    }

    private record RunOwner(UUID runId, UUID projectId, UUID scheduleId, String workerId) {}

    private void limitLockWait() {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            // H2 already has a finite lock timeout. Use a transaction-local bound in PostgreSQL.
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET LOCAL lock_timeout = '5s'");
                }
            }
            return null;
        });
    }

    private void allowProtectedDeleteInCurrentPostgresTransaction() {
        var connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        try {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
            try (var statement = connection.createStatement()) {
                statement.execute("SET LOCAL hgsdlc.allow_benchmark_purge = 'true'");
            }
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("Could not authorize protected Run purge", ex);
        }
    }

    private void clearRunReferences(List<UUID> runIds, Instant now) {
        for (RunScheduleEntity schedule : runScheduleRepository.findByLastRunIdIn(runIds)) {
            schedule.setLastRunId(null);
            schedule.setLastRunStatus(null);
            schedule.setUpdatedAt(now);
        }
        projectRepository.clearLastRunReferences(runIds, now);
    }
}
