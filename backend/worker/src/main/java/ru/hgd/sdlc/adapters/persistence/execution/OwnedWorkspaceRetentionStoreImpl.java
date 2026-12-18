package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionStore;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class OwnedWorkspaceRetentionStoreImpl implements OwnedWorkspaceRetentionStore {
    private static final String CANDIDATES = """
            SELECT r.id, r.workspace_root, r.status, r.cleared_at,
                GREATEST(r.created_at, r.queued_at, r.started_at, r.finished_at,
                    (SELECT MAX(a.event_time) FROM audit_events a WHERE a.run_id = r.id)) AS last_activity
            FROM runs r
            WHERE r.worker_id = ? AND r.workspace_root IS NOT NULL AND NOT r.benchmark_protected
                AND r.status IN ('COMPLETED', 'FAILED', 'CANCELLED', 'CRASHED', 'WAITING_GATE')
                AND r.queued_gate_id IS NULL AND r.pending_gate_id IS NULL
                AND NOT EXISTS (SELECT 1 FROM debug_continuations d
                    WHERE d.run_id = r.id AND d.status <> 'COMMITTED')
                AND NOT EXISTS (SELECT 1 FROM failure_snapshot_operations s
                    WHERE s.run_id = r.id AND s.has_unresolved_local_snapshot)
                AND NOT EXISTS (SELECT 1 FROM run_workspace_cleanup_log l
                    WHERE l.run_id = r.id AND l.cleaned_at >= r.cleared_at)
            """;

    private static final RowMapper<Candidate> MAP = (row, index) -> {
        var cleared = row.getObject("cleared_at", OffsetDateTime.class);
        return new Candidate(row.getObject("id", UUID.class), row.getString("workspace_root"),
                RunStatus.valueOf(row.getString("status")),
                row.getObject("last_activity", OffsetDateTime.class).toInstant(),
                cleared == null ? null : cleared.toInstant());
    };

    private final JdbcTemplate jdbc;
    private final RunChangeRecorder changes;

    public OwnedWorkspaceRetentionStoreImpl(JdbcTemplate jdbc, RunChangeRecorder changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    @Override
    public List<Candidate> findCandidates(String workerId) {
        return jdbc.query(CANDIDATES + " ORDER BY r.created_at DESC", MAP, workerId);
    }

    @Override
    public Optional<Candidate> lockCandidate(String workerId, UUID runId, String workspacePath) {
        if (jdbc.queryForList("""
                SELECT id FROM runs WHERE worker_id = ? AND id = ? AND workspace_root = ? FOR UPDATE
                """, UUID.class, workerId, runId, workspacePath).isEmpty()) {
            return Optional.empty();
        }
        // Re-read pins and status in a fresh READ COMMITTED statement after obtaining the Run lock.
        return jdbc.query(CANDIDATES + " AND r.id = ? AND r.workspace_root = ?",
                MAP, workerId, runId, workspacePath).stream().findFirst();
    }

    @Override
    public boolean markCleared(UUID runId, Instant clearedAt) {
        boolean cleared = jdbc.update("""
                UPDATE runs SET cleared_at = ?, resource_version = resource_version + 1
                WHERE id = ? AND cleared_at IS NULL
                """, clearedAt.atOffset(ZoneOffset.UTC), runId) == 1;
        if (cleared) {
            changes.record(runId, RunChangeKind.RUN_CHANGED);
        }
        return cleared;
    }
}
