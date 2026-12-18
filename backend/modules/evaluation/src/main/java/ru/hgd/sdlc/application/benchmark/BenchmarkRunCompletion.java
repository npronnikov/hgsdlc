package ru.hgd.sdlc.application.benchmark;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

final class BenchmarkRunCompletion {
    private BenchmarkRunCompletion() {}

    static void finishParentIfTerminal(JdbcTemplate jdbc, UUID benchmarkRunId) {
        jdbc.update("""
                UPDATE benchmark_runs b
                SET status=CASE WHEN EXISTS (SELECT 1 FROM benchmark_run_cases c
                    WHERE c.benchmark_run_id=b.id AND c.status<>'CANCELLED')
                    THEN 'COMPLETED' ELSE 'CANCELLED' END,
                    finished_at=clock_timestamp(), resource_version=resource_version+1
                WHERE b.id=? AND b.status='RUNNING' AND NOT EXISTS (
                    SELECT 1 FROM benchmark_run_cases c WHERE c.benchmark_run_id=b.id AND c.status IN
                        ('PENDING','PREPARING','RUNNING','ASSISTANCE_REQUIRED','EVIDENCE_PENDING','EVIDENCE_COLLECTING','JUDGING')
                )
                """, benchmarkRunId);
    }
}
