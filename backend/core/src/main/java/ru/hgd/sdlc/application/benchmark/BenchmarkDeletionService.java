package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkDeletionService {
    private final JdbcTemplate jdbc;
    private final Optional<BenchmarkLocalEvidenceCleanup> evidenceCleanup;

    private WorkspaceCleanupQueue queue;

    @Autowired
    void configureQueue(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean schemaV2,
            ObjectProvider<WorkspaceCleanupQueue> queues) {
        queue = schemaV2 ? queues.getObject() : null;
    }

    @Transactional
    public void deleteRun(UUID runId) {
        UUID benchmarkId = jdbc.query("SELECT benchmark_id FROM benchmark_runs WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), runId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Benchmark run not found: " + runId));
        var owners = lockCleanupOwners("""
                SELECT DISTINCT worker_id FROM benchmark_run_cases WHERE benchmark_run_id=?
                """, runId);
        lockBenchmark(benchmarkId);
        deleteLockedRun(runId, owners);
    }

    @Transactional
    public void deleteBenchmark(UUID benchmarkId) {
        var owners = lockCleanupOwners("""
                SELECT DISTINCT c.worker_id FROM benchmark_run_cases c
                JOIN benchmark_runs r ON r.id=c.benchmark_run_id WHERE r.benchmark_id=?
                """, benchmarkId);
        lockBenchmark(benchmarkId);
        List<UUID> runIds = jdbc.query("SELECT id FROM benchmark_runs WHERE benchmark_id=? ORDER BY id",
                (rs, row) -> rs.getObject(1, UUID.class), benchmarkId);
        for (UUID runId : runIds) deleteLockedRun(runId, owners);
        jdbc.update("DELETE FROM benchmarks WHERE id=?", benchmarkId);
    }

    private Set<String> lockCleanupOwners(String sql, UUID targetId) {
        if (queue == null) {
            return Set.of();
        }
        Set<String> owners = Set.copyOf(jdbc.queryForList(sql, String.class, targetId));
        if (!queue.lockOwners(owners)) {
            throw new ConflictException("Benchmark case owner registration changed before deletion");
        }
        return owners;
    }

    private void enqueueCaseEvidence(UUID runId, Set<String> owners) {
        // The parent status and case assignment are re-read under their locks. A case may
        // have a published directory even if its evidence database write did not commit.
        var cases = jdbc.query("""
                SELECT c.id, c.worker_id, c.ordinal, w.workspace_root, e.root_path
                FROM benchmark_run_cases c
                JOIN run_workers w ON w.worker_id=c.worker_id
                LEFT JOIN benchmark_case_evidence e ON e.run_case_id=c.id
                WHERE c.benchmark_run_id=? ORDER BY c.id FOR UPDATE OF c
                """, (row, index) -> new EvidenceCase(row.getObject("id", UUID.class),
                row.getString("worker_id"), row.getInt("ordinal"), row.getString("workspace_root"),
                row.getString("root_path")), runId);
        for (EvidenceCase item : cases) {
            if (!owners.contains(item.workerId())) {
                throw new ConflictException("Benchmark case ownership changed before deletion");
            }
            String targetKey = runId + "/" + item.id() + "/" + item.ordinal();
            queue.enqueue(item.workerId(), Kind.BENCHMARK_EVIDENCE, targetKey, evidencePath(runId, item));
        }
    }

    private static Path evidencePath(UUID benchmarkRunId, EvidenceCase item) {
        try {
            Path root = Path.of(item.workspaceRoot());
            Path path = root.resolve("benchmark-evidence").resolve(benchmarkRunId.toString())
                    .resolve("case-" + item.ordinal());
            if (item.ordinal() > 0 && root.isAbsolute() && root.normalize().toString().equals(item.workspaceRoot())
                    && (item.storedRoot() == null || item.storedRoot().equals(path.toString()))) {
                return path;
            }
        } catch (InvalidPathException invalid) {
            throw new ConflictException("Invalid evidence workspace for benchmark case " + item.id());
        }
        throw new ConflictException("Invalid evidence workspace for benchmark case " + item.id());
    }

    private record EvidenceCase(UUID id, String workerId, int ordinal, String workspaceRoot, String storedRoot) {}

    private void lockBenchmark(UUID benchmarkId) {
        if (jdbc.query("SELECT id FROM benchmarks WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), benchmarkId).isEmpty()) {
            throw new NotFoundException("Benchmark not found: " + benchmarkId);
        }
    }

    private void deleteLockedRun(UUID runId, Set<String> owners) {
        List<String> statuses = jdbc.query("SELECT status FROM benchmark_runs WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getString(1), runId);
        if (statuses.isEmpty()) throw new NotFoundException("Benchmark run not found: " + runId);
        if (!List.of("COMPLETED", "FAILED", "CANCELLED", "DRAFT").contains(statuses.getFirst())) {
            throw new ConflictException("Active benchmark run cannot be deleted: " + runId);
        }
        if (queue == null) {
            var local = evidenceCleanup.orElseThrow(() -> new IllegalStateException("Legacy evidence cleanup is unavailable"));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    local.deleteEvidence(runId);
                }
            });
        } else {
            enqueueCaseEvidence(runId, owners);
        }
        jdbc.update("""
                DELETE FROM benchmark_user_decisions WHERE recommendation_id IN (
                    SELECT r.id FROM benchmark_recommendations r
                    JOIN benchmark_comparison_snapshots s ON s.id=r.comparison_snapshot_id
                    WHERE s.benchmark_run_id=?)
                """, runId);
        jdbc.update("""
                DELETE FROM benchmark_recommendations WHERE comparison_snapshot_id IN (
                    SELECT id FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?)
                """, runId);
        jdbc.update("DELETE FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?", runId);
        jdbc.update("""
                DELETE FROM benchmark_evaluations WHERE run_case_id IN (
                    SELECT id FROM benchmark_run_cases WHERE benchmark_run_id=?)
                """, runId);
        jdbc.update("DELETE FROM benchmark_run_cases WHERE benchmark_run_id=?", runId);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=NULL WHERE id=?", runId);
        jdbc.update("DELETE FROM benchmark_judge_configs WHERE benchmark_run_id=?", runId);
        jdbc.update("DELETE FROM benchmark_runs WHERE id=?", runId);
    }
}
