package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkRunVerdictTest {
    private JdbcTemplate jdbc;
    private BenchmarkDefinitionService service;
    private final UUID benchmarkId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:benchmark-verdict-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, benchmark_id UUID, reference_flow VARCHAR(255), challenger_flow VARCHAR(255))");
        jdbc.execute("CREATE TABLE benchmark_comparison_snapshots(id UUID PRIMARY KEY, benchmark_run_id UUID, version_no INT)");
        jdbc.execute("CREATE TABLE benchmark_recommendations(id UUID PRIMARY KEY, benchmark_run_id UUID, comparison_snapshot_id UUID, recommended_flow VARCHAR(255))");
        jdbc.execute("CREATE TABLE benchmark_user_decisions(id UUID PRIMARY KEY, recommendation_id UUID, decision VARCHAR(16), decided_at TIMESTAMP)");
        jdbc.update("INSERT INTO benchmark_runs VALUES(?,?,?,?)", runId, benchmarkId, "reference@1", "candidate@2");
        service = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), null, null);
    }

    @Test
    void usesLatestComparisonAndDoesNotReuseRecommendationWhenLatestHasNone() {
        var empty = service.verdictsForBenchmark(benchmarkId).get(runId);
        assertNull(empty.systemRecommendation());
        assertNull(empty.userDecision());
        recommendation(1, "candidate@2");
        assertEquals("RECOMMEND", service.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation());
        recommendation(2, "reference@1");
        assertEquals("NOT_RECOMMEND", service.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation());
        recommendation(3, null);
        assertEquals("INCONCLUSIVE", service.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation());
        jdbc.update("INSERT INTO benchmark_comparison_snapshots VALUES(?,?,?)", UUID.randomUUID(), runId, 4);
        assertNull(service.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation());
        assertTrue(service.verdictsForBenchmark(UUID.randomUUID()).isEmpty());
    }

    @ParameterizedTest
    @CsvSource(value = {
            "ACCEPT,candidate@2,RECOMMEND", "REJECT,candidate@2,NOT_RECOMMEND",
            "ACCEPT,reference@1,NOT_RECOMMEND", "REJECT,reference@1,RECOMMEND",
            "DEFER,candidate@2,DEFER", "ACCEPT,NULL,DEFER",
            "RECOMMEND,NULL,RECOMMEND", "NOT_RECOMMEND,NULL,NOT_RECOMMEND"
    }, nullValues = "NULL")
    void userDecisionKeepsItsMeaningAfterNewRecommendation(String decision, String flow, String expected) {
        UUID original = recommendation(1, flow);
        jdbc.update("INSERT INTO benchmark_user_decisions VALUES(?,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), original, decision);
        recommendation(2, "candidate@2");

        var verdict = service.verdictsForBenchmark(benchmarkId).get(runId);
        assertEquals("RECOMMEND", verdict.systemRecommendation());
        assertEquals(expected, verdict.userDecision());
    }

    private UUID recommendation(int version, String flow) {
        UUID snapshot = UUID.randomUUID();
        UUID recommendation = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_comparison_snapshots VALUES(?,?,?)", snapshot, runId, version);
        jdbc.update("INSERT INTO benchmark_recommendations VALUES(?,?,?,?)", recommendation, runId, snapshot, flow);
        return recommendation;
    }
}
