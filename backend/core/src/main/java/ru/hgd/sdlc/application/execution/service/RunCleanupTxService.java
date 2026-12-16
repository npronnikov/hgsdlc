package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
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
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGatePurgeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;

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
 * Deletes Run metadata and records DB2 workspace jobs in one transaction. A separate bean
 * lets the legacy orchestrator wait for commit before deleting files.
 */
@Service
@RequiredArgsConstructor
public class RunCleanupTxService {

    @Autowired(required = false)
    private javax.sql.DataSource dataSource;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    private WorkspaceCleanupQueue queue;

    private final GateChatStore gateChatStore;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ProjectRepository projectRepository;
    private final ExternalGatePurgeRepository externalGatePurgeRepository;
    private final RunExternalGateBindingRepository externalGateBindingRepository;

    @Autowired
    void configureQueue(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2,
            ObjectProvider<WorkspaceCleanupQueue> queues) {
        queue = schemaV2 ? queues.getObject() : null;
    }

    /**
     * All purge DB mutations in one commit: reference clears, chat, hooks, audits, rows.
     * Schedules/projects are (re)loaded INSIDE this transaction: they are independently
     * mutable (a schedule tick sets last_run_id in its own TX), and merging a snapshot
     * loaded outside would fail the whole purge on the @Version check — or worse, without
     * one, silently clobber a freshly written reference.
     */
    @Transactional
    public void purgeRunData(List<UUID> runIds, List<UUID> gateIds, Instant now) {
        purgeRunData(runIds, gateIds, now, false);
    }

    @Transactional
    public void purgeRunData(List<UUID> runIds, List<UUID> gateIds, Instant now, boolean includeBenchmarkRuns) {
        purgeRunData(runIds, gateIds, now, includeBenchmarkRuns, "system");
    }

    @Transactional
    public void purgeRunData(List<UUID> runIds, List<UUID> gateIds, Instant now, boolean includeBenchmarkRuns, String actor) {
        Map<UUID, RunOwner> owners = queue == null || runIds.isEmpty() ? Map.of() : lockOwnedPurgeScope(runIds);
        List<RunEntity> lockedRuns = new ArrayList<>();
        // Candidate discovery is outside this transaction. Lock and recheck before
        // deleting anything so a concurrent Retry reservation cannot be bypassed.
        for (UUID runId : runIds.stream().sorted().toList()) {
            var run = runRepository.findByIdForUpdate(runId)
                    .orElseThrow(() -> new ConflictException("Run changed before purge: " + runId));
            RunStatus status = run.getStatus();
            boolean purgeable = status == RunStatus.COMPLETED || status == RunStatus.FAILED
                    || status == RunStatus.CANCELLED
                    || (status == RunStatus.CRASHED
                        && (RunStartFailure.isNonRecoverable(run.getErrorCode())
                            || externalGateBindingRepository.existsByRunIdAndDeletedAdapter(runId)));
            if (!purgeable || run.getExternalGateRetryReservedAt() != null) {
                throw new ConflictException("Run changed before purge: " + runId);
            }
            if (run.isBenchmarkProtected() && !includeBenchmarkRuns) {
                throw new ConflictException("Protected benchmark Run requires explicit operator purge: " + runId);
            }
            lockedRuns.add(run);
        }
        if (queue != null && !runIds.isEmpty()) {
            if (!owners.equals(readOwners(runIds))) {
                throw new ConflictException("Run ownership changed before purge");
            }
            if (!pinnedRuns(runIds).isEmpty()) {
                throw new ConflictException("Run has a pending debug continuation or unresolved failure snapshot");
            }
            for (RunEntity run : lockedRuns) {
                queue.enqueue(owners.get(run.getId()).workerId(), Kind.RUN, run.getId().toString(),
                        storedWorkspacePath(run));
            }
            gateIds = gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds).stream()
                    .map(GateInstanceEntity::getId).toList();
        }
        if (includeBenchmarkRuns) allowProtectedDeleteInCurrentPostgresTransaction();
        if (jdbcTemplate != null) {
            String idsJson = "[" + runIds.stream().map(id -> "\"" + id + "\"")
                    .collect(java.util.stream.Collectors.joining(",")) + "]";
            jdbcTemplate.update("INSERT INTO run_purge_audit(id,actor,included_benchmark_runs,run_uuids_json,purged_at) VALUES(?,?,?,?,?)",
                    UUID.randomUUID(), actor == null || actor.isBlank() ? "system" : actor,
                    includeBenchmarkRuns, idsJson, java.sql.Timestamp.from(now));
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
        }
        clearRunReferences(runIds, now);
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
        if (!owners.isEmpty()) {
            events.publishEvent(new WorkspaceCleanupQueued(
                    owners.values().stream().map(RunOwner::workerId).collect(Collectors.toSet())));
        }
    }

    boolean usesOwnedCleanupQueue() {
        return queue != null;
    }

    List<RunEntity> excludePinnedRuns(List<RunEntity> runs) {
        if (queue == null || runs.isEmpty()) {
            return runs;
        }
        Set<UUID> pinned = pinnedRuns(runs.stream().map(RunEntity::getId).toList());
        return runs.stream().filter(run -> !pinned.contains(run.getId())).toList();
    }

    static Path storedWorkspacePath(RunEntity run) {
        String stored = run.getWorkspaceRoot();
        if (stored != null && !stored.isBlank()) {
            try {
                Path path = Path.of(stored);
                if (path.isAbsolute() && path.normalize().toString().equals(stored)
                        && path.getFileName() != null && run.getId().toString().equals(path.getFileName().toString())) {
                    return path;
                }
            } catch (InvalidPathException invalid) {
                throw new ConflictException("Invalid stored workspace for Run " + run.getId());
            }
        }
        throw new ConflictException("Invalid stored workspace for Run " + run.getId());
    }

    private Map<UUID, RunOwner> lockOwnedPurgeScope(List<UUID> runIds) {
        Map<UUID, RunOwner> owners = readOwners(runIds);
        if (!owners.keySet().containsAll(runIds)) {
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

    private void allowProtectedDeleteInCurrentPostgresTransaction() {
        if (dataSource == null) return; // unit tests construct the service directly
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
        for (Project project : projectRepository.findByLastRunIdIn(runIds)) {
            project.setLastRunId(null);
            project.setUpdatedAt(now);
        }
    }
}
