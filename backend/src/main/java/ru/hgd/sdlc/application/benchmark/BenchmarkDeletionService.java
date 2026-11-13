package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkDeletionService {
    private final JdbcTemplate jdbc;
    private final BenchmarkEvidenceCleanupService evidenceCleanup;

    @Transactional
    public void deleteRun(UUID runId) {
        UUID benchmarkId = jdbc.query("SELECT benchmark_id FROM benchmark_runs WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), runId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Benchmark run not found: " + runId));
        lockBenchmark(benchmarkId);
        deleteLockedRun(runId);
    }

    @Transactional
    public void deleteBenchmark(UUID benchmarkId) {
        lockBenchmark(benchmarkId);
        List<UUID> runIds = jdbc.query("SELECT id FROM benchmark_runs WHERE benchmark_id=? ORDER BY id",
                (rs, row) -> rs.getObject(1, UUID.class), benchmarkId);
        for (UUID runId : runIds) deleteLockedRun(runId);
        jdbc.update("DELETE FROM benchmarks WHERE id=?", benchmarkId);
    }

    private void lockBenchmark(UUID benchmarkId) {
        if (jdbc.query("SELECT id FROM benchmarks WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), benchmarkId).isEmpty()) {
            throw new NotFoundException("Benchmark not found: " + benchmarkId);
        }
    }

    private void deleteLockedRun(UUID runId) {
        List<String> statuses = jdbc.query("SELECT status FROM benchmark_runs WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getString(1), runId);
        if (statuses.isEmpty()) throw new NotFoundException("Benchmark run not found: " + runId);
        if (!List.of("COMPLETED", "FAILED", "CANCELLED", "DRAFT").contains(statuses.getFirst())) {
            throw new ConflictException("Active benchmark run cannot be deleted: " + runId);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                evidenceCleanup.deleteEvidence(runId);
            }
        });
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
