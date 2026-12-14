package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

@RequiredArgsConstructor
public class BenchmarkJudgeRetry {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<BenchmarkCaseOwnership> ownership;

    @Transactional
    public void retry(UUID caseId) {
        retry(jdbc, ownership::getObject, caseId);
    }

    static void retry(JdbcTemplate jdbc, Supplier<BenchmarkCaseOwnership> readyCaseOwnership, UUID caseId) {
        List<UUID> benchmarkIds = jdbc.query("SELECT benchmark_run_id FROM benchmark_run_cases WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), caseId);
        if (benchmarkIds.isEmpty()) throw new NotFoundException("Benchmark case not found: " + caseId);
        UUID benchmarkId = benchmarkIds.getFirst();
        if (readyCaseOwnership != null) {
            String workerId = jdbc.queryForList("SELECT worker_id FROM benchmark_run_cases WHERE id=? AND worker_id IS NOT NULL",
                    String.class, caseId).stream().findFirst()
                    .orElseThrow(() -> new NotFoundException("Benchmark case not found: " + caseId));
            readyCaseOwnership.get().lockReadyWorker(workerId);
        }
        if (jdbc.queryForList("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, benchmarkId).isEmpty()) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
        int updated = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status=CASE WHEN status='EVIDENCE_FAILED' THEN 'EVIDENCE_PENDING' ELSE 'JUDGING' END,
                    judge_status=CASE WHEN status='EVIDENCE_FAILED' THEN 'NOT_RUN' ELSE 'PENDING' END,
                    dispatch_token=NULL, dispatch_lease_until=NULL, error_code=NULL, error_message=NULL,
                    health_reason=NULL, health_checked_at=NULL, resource_version=resource_version+1
                WHERE id=? AND (status='EVIDENCE_FAILED' OR (status IN ('EVALUATION_FAILED','EVALUATED') AND EXISTS
                    (SELECT 1 FROM benchmark_case_evidence e WHERE e.run_case_id=benchmark_run_cases.id)))
                  AND source_run_id IS NOT NULL AND candidate_run_id IS NOT NULL
                """, caseId);
        if (updated != 1) throw new ConflictException("Evaluation retry requires a failed preparation or completed evaluation and available source and candidate Runs");
        jdbc.update("UPDATE benchmark_runs SET status='RUNNING', finished_at=NULL, resource_version=resource_version+1 WHERE id=?",
                benchmarkId);
    }
}
