package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class BenchmarkDeletionServiceTest {
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private BenchmarkEvidenceCleanupService evidence;
    private BenchmarkDeletionService deletion;
    private UUID benchmarkId;
    private UUID basketId;
    private UUID workflowRunId;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:benchmark-delete-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        evidence = mock(BenchmarkEvidenceCleanupService.class);
        deletion = new BenchmarkDeletionService(jdbc, java.util.Optional.of(evidence));
        jdbc.execute("CREATE TABLE runs(id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE benchmark_baskets(id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE benchmarks(id UUID PRIMARY KEY, basket_id UUID NOT NULL REFERENCES benchmark_baskets(id))");
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, benchmark_id UUID NOT NULL REFERENCES benchmarks(id), status VARCHAR(32) NOT NULL, judge_config_id UUID)");
        jdbc.execute("CREATE TABLE benchmark_judge_configs(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE)");
        jdbc.execute("ALTER TABLE benchmark_runs ADD CONSTRAINT fk_judge_config FOREIGN KEY(judge_config_id) REFERENCES benchmark_judge_configs(id)");
        jdbc.execute("CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE, source_run_id UUID REFERENCES runs(id), candidate_run_id UUID REFERENCES runs(id))");
        jdbc.execute("CREATE TABLE benchmark_case_evidence(id UUID PRIMARY KEY, run_case_id UUID NOT NULL REFERENCES benchmark_run_cases(id) ON DELETE CASCADE)");
        jdbc.execute("CREATE TABLE benchmark_process_metrics(id UUID PRIMARY KEY, run_case_id UUID NOT NULL REFERENCES benchmark_run_cases(id) ON DELETE CASCADE)");
        jdbc.execute("CREATE TABLE benchmark_evaluations(id UUID PRIMARY KEY, run_case_id UUID NOT NULL REFERENCES benchmark_run_cases(id) ON DELETE CASCADE, judge_config_id UUID NOT NULL REFERENCES benchmark_judge_configs(id))");
        jdbc.execute("CREATE TABLE benchmark_comparison_snapshots(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE)");
        jdbc.execute("CREATE TABLE benchmark_recommendations(id UUID PRIMARY KEY, comparison_snapshot_id UUID NOT NULL REFERENCES benchmark_comparison_snapshots(id))");
        jdbc.execute("CREATE TABLE benchmark_user_decisions(id UUID PRIMARY KEY, recommendation_id UUID NOT NULL REFERENCES benchmark_recommendations(id))");
        benchmarkId = UUID.randomUUID();
        basketId = UUID.randomUUID();
        workflowRunId = UUID.randomUUID();
        jdbc.update("INSERT INTO runs(id) VALUES(?)", workflowRunId);
        jdbc.update("INSERT INTO benchmark_baskets(id) VALUES(?)", basketId);
        jdbc.update("INSERT INTO benchmarks(id,basket_id) VALUES(?,?)", benchmarkId, basketId);
    }

    @Test
    void deleteCompletedRunRemovesReportAndEvidenceAfterCommitButKeepsWorkflowRuns() {
        UUID runId = insertRun("COMPLETED");
        UUID judgeId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();
        UUID recommendationId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_judge_configs(id,benchmark_run_id) VALUES(?,?)", judgeId, runId);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judgeId, runId);
        jdbc.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,source_run_id,candidate_run_id) VALUES(?,?,?,?)",
                caseId, runId, workflowRunId, workflowRunId);
        jdbc.update("INSERT INTO benchmark_case_evidence(id,run_case_id) VALUES(?,?)", UUID.randomUUID(), caseId);
        jdbc.update("INSERT INTO benchmark_process_metrics(id,run_case_id) VALUES(?,?)", UUID.randomUUID(), caseId);
        jdbc.update("INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id) VALUES(?,?,?)",
                UUID.randomUUID(), caseId, judgeId);
        jdbc.update("INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id) VALUES(?,?)", snapshotId, runId);
        jdbc.update("INSERT INTO benchmark_recommendations(id,comparison_snapshot_id) VALUES(?,?)", recommendationId, snapshotId);
        jdbc.update("INSERT INTO benchmark_user_decisions(id,recommendation_id) VALUES(?,?)", UUID.randomUUID(), recommendationId);

        transaction.executeWithoutResult(status -> {
            deletion.deleteRun(runId);
            verifyNoInteractions(evidence);
        });

        for (String table : new String[]{"benchmark_runs", "benchmark_run_cases", "benchmark_case_evidence",
                "benchmark_process_metrics", "benchmark_evaluations", "benchmark_judge_configs",
                "benchmark_comparison_snapshots", "benchmark_recommendations", "benchmark_user_decisions"}) {
            assertEquals(0, count(table), table);
        }
        assertEquals(1, count("benchmarks"));
        assertEquals(1, count("benchmark_baskets"));
        assertEquals(1, count("runs"));
        verify(evidence).deleteEvidence(runId);
    }

    @Test
    void activeRunBlocksDeletionOfRunAndBenchmark() {
        UUID runId = insertRun("RUNNING");

        assertThrows(ConflictException.class, () -> transaction.executeWithoutResult(status -> deletion.deleteRun(runId)));
        assertThrows(ConflictException.class, () -> transaction.executeWithoutResult(status -> deletion.deleteBenchmark(benchmarkId)));
        assertEquals(1, count("benchmark_runs"));
        assertEquals(1, count("benchmarks"));
        verifyNoInteractions(evidence);
    }

    @Test
    void rolledBackDeletionKeepsEvidenceAndDatabaseRows() {
        UUID runId = insertRun("COMPLETED");

        transaction.executeWithoutResult(status -> {
            deletion.deleteRun(runId);
            status.setRollbackOnly();
        });

        assertEquals(1, count("benchmark_runs"));
        verifyNoInteractions(evidence);
    }

    @Test
    void deletingBenchmarkDeletesEveryRunButKeepsBasket() {
        UUID first = insertRun("COMPLETED");
        UUID second = insertRun("DRAFT");

        transaction.executeWithoutResult(status -> deletion.deleteBenchmark(benchmarkId));

        assertEquals(0, count("benchmarks"));
        assertEquals(0, count("benchmark_runs"));
        assertEquals(1, count("benchmark_baskets"));
        verify(evidence).deleteEvidence(first);
        verify(evidence).deleteEvidence(second);
    }

    private UUID insertRun(String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_runs(id,benchmark_id,status) VALUES(?,?,?)", id, benchmarkId, status);
        return id;
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
