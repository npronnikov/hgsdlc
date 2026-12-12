package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BenchmarkReportComparisonTest {
    final UUID runId = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
    final ObjectMapper json = new ObjectMapper();
    JdbcTemplate jdbc;
    BenchmarkReportService reports;
    TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:comparison_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        var manager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(manager);
        var runs = mock(BenchmarkRunService.class);
        reports = new BenchmarkReportService(jdbc, json, runs, manager, null);
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, status VARCHAR)");
        jdbc.execute("CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, ordinal INT)");
        jdbc.execute("""
                CREATE TABLE benchmark_evaluations(id UUID PRIMARY KEY, run_case_id UUID, attempt_no INT,
                    status VARCHAR, schema_hash VARCHAR, reference_result_json VARCHAR, challenger_result_json VARCHAR,
                    validation_errors_json VARCHAR, created_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_comparison_snapshots(id UUID PRIMARY KEY, benchmark_run_id UUID,
                    version_no INT, schema_hash VARCHAR, evaluation_ids_json VARCHAR, summary_json VARCHAR, created_at TIMESTAMP,
                    UNIQUE(benchmark_run_id, version_no))
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_recommendations(id UUID PRIMARY KEY, benchmark_run_id UUID,
                    comparison_snapshot_id UUID, recommended_flow VARCHAR, reason VARCHAR, created_at TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_user_decisions(id UUID PRIMARY KEY, recommendation_id UUID, decision VARCHAR,
                    comment VARCHAR, decided_by VARCHAR, decided_at TIMESTAMP)
                """);
        jdbc.update("INSERT INTO benchmark_runs VALUES(?, 'COMPLETED')", runId);
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?,1)", first, runId);
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?,2)", second, runId);
        var run = mock(BenchmarkRunService.RunView.class);
        when(run.status()).thenReturn("COMPLETED");
        when(run.referenceFlow()).thenReturn("reference@1");
        when(run.challengerFlow()).thenReturn("candidate@1");
        var a = mock(BenchmarkRunService.CaseView.class);
        var b = mock(BenchmarkRunService.CaseView.class);
        when(a.id()).thenReturn(first);
        when(b.id()).thenReturn(second);
        when(a.status()).thenAnswer(call -> latestStatus(first));
        when(b.status()).thenAnswer(call -> latestStatus(second));
        when(run.cases()).thenReturn(List.of(a, b));
        when(runs.get(runId)).thenReturn(run);
    }

    @Test
    void latestInvalidAttemptRemovesPreviousScoreAndReducesCoverageWithoutChangingDecision() throws Exception {
        evaluate(first, 1, "VALID", "schema", 80);
        evaluate(second, 1, "VALID", "schema", 100);
        reports.compareCompleted();
        UUID recommendation = jdbc.queryForObject("SELECT id FROM benchmark_recommendations", UUID.class);
        transaction.executeWithoutResult(ignored -> reports.decide(recommendation, "RECOMMEND", "keep choice", "user"));
        assertEquals(1.0, summary().path("coverage").asDouble());
        assertEquals(90.0, summary().path("challenger").path("correctness").asDouble());
        evaluate(second, 2, "INVALID", "schema", 0);
        reports.compareCompleted();
        assertEquals(0.5, summary().path("coverage").asDouble());
        assertEquals(1, summary().path("comparable_cases").asInt());
        assertEquals(80.0, summary().path("challenger").path("correctness").asDouble());
        assertEquals(second.toString(), summary().path("excluded_cases").get(0).path("case_id").asText());
        assertNull(jdbc.queryForObject("SELECT recommended_flow FROM benchmark_recommendations ORDER BY created_at DESC LIMIT 1", String.class));
        assertEquals("RECOMMEND", reports.decisionsForRun(runId).getFirst().decision());
        assertEquals(1, count("benchmark_user_decisions"));
    }

    @Test
    void sameEvaluationsDoNotCreateDuplicateSnapshotsOrRecommendations() {
        evaluate(first, 1, "VALID", "schema", 80);
        evaluate(second, 1, "VALID", "schema", 90);
        reports.compareCompleted();
        reports.compareCompleted();
        assertEquals(1, count("benchmark_comparison_snapshots"));
        assertEquals(1, count("benchmark_recommendations"));
    }

    @Test
    void latestValidAttemptReplacesOldScoresInsteadOfDoubleCounting() throws Exception {
        evaluate(first, 1, "VALID", "schema", 80);
        evaluate(second, 1, "VALID", "schema", 100);
        reports.compareCompleted();
        evaluate(second, 2, "VALID", "schema", 80);
        reports.compareCompleted();
        assertEquals(2, summary().path("comparable_cases").asInt());
        assertEquals(80.0, summary().path("challenger").path("correctness").asDouble());
        assertEquals(2, count("benchmark_comparison_snapshots"));
    }

    @Test
    void incompatibleSchemasCannotPublishPartialSnapshotOrRecommendation() {
        evaluate(first, 1, "VALID", "schema-a", 80);
        evaluate(second, 1, "VALID", "schema-b", 90);
        assertThrows(ConflictException.class, () -> transaction.executeWithoutResult(ignored -> reports.compareIfChanged(runId)));
        assertEquals(0, count("benchmark_comparison_snapshots"));
        assertEquals(0, count("benchmark_recommendations"));
    }

    @Test
    void noValidResultsProduceZeroCoverageAndNoRecommendation() throws Exception {
        evaluate(first, 1, "INVALID", "schema", 0);
        evaluate(second, 1, "INTERRUPTED", "schema", 0);
        reports.compareCompleted();
        reports.compareCompleted();
        assertEquals(0.0, summary().path("coverage").asDouble());
        assertTrue(summary().path("challenger").path("correctness").isNull());
        assertEquals(0, count("benchmark_recommendations"));
        assertEquals(1, count("benchmark_comparison_snapshots"));
    }

    private void evaluate(UUID caseId, int attempt, String status, String schema, int score) {
        String metrics = "{\"completeness\":" + score + ",\"correctness\":" + score
                + ",\"test_coverage\":" + score + ",\"critical_vulnerabilities\":0,\"critical_errors\":0,\"verdict\":\"PASS\"}";
        jdbc.update("INSERT INTO benchmark_evaluations VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), caseId, attempt, status, schema, metrics.replace(":" + score, ":70"), metrics, "[]");
    }

    private String latestStatus(UUID caseId) {
        var values = jdbc.queryForList("SELECT status FROM benchmark_evaluations WHERE run_case_id=? ORDER BY attempt_no DESC LIMIT 1", String.class, caseId);
        return !values.isEmpty() && "VALID".equals(values.getFirst()) ? "EVALUATED" : "EVALUATION_FAILED";
    }

    private JsonNode summary() throws Exception {
        return json.readTree(jdbc.queryForObject("SELECT summary_json FROM benchmark_comparison_snapshots ORDER BY version_no DESC LIMIT 1", String.class));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
