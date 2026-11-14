package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGatePurgeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Single-transaction bulk delete of run rows (transaction audit, defect H3). A separate bean
 * on purpose: RunCleanupService must NOT call this via {@code this} (proxy bypass) and must
 * run the workspace FS deletion only AFTER this transaction commits — deleting GBs of git
 * clones inside the TX held a pool connection for minutes, and an IOException rolled the DB
 * rows back over directories that were already irreversibly gone.
 */
@Service
@RequiredArgsConstructor
public class RunCleanupTxService {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private javax.sql.DataSource dataSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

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
    }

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
