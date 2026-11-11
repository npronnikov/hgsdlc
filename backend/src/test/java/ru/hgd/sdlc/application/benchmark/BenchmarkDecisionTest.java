package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkDecisionTest {
    private JdbcTemplate jdbc;
    private BenchmarkReportService service;
    private TransactionTemplate transaction;
    private final UUID runId = UUID.randomUUID();
    private final UUID recommendationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:benchmark-decisions-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        var manager = new DataSourceTransactionManager(source);
        transaction = new TransactionTemplate(manager);
        service = new BenchmarkReportService(jdbc, new ObjectMapper(), null, manager, null);
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE benchmark_recommendations(id UUID PRIMARY KEY, benchmark_run_id UUID, recommended_flow VARCHAR(255))");
        jdbc.execute("""
                CREATE TABLE benchmark_user_decisions(id UUID PRIMARY KEY, recommendation_id UUID,
                    decision VARCHAR(32), comment VARCHAR(255), decided_by VARCHAR(255), decided_at TIMESTAMP)
                """);
        jdbc.update("INSERT INTO benchmark_runs VALUES(?)", runId);
        jdbc.update("INSERT INTO benchmark_recommendations VALUES(?,?,?)", recommendationId, runId, "reference@1");
    }

    @Test
    void decisionSurvivesNewRecommendationsAndCannotBeRepeated() {
        var saved = transaction.execute(status -> service.decide(recommendationId, "REJECT", "Use candidate", "reviewer"));
        UUID nextRecommendation = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_recommendations VALUES(?,?,?)", nextRecommendation, runId, "candidate@2");

        var decisions = service.decisionsForRun(runId);
        assertEquals(1, decisions.size());
        assertEquals(saved.id(), decisions.getFirst().id());
        assertEquals("reference@1", decisions.getFirst().recommendedFlow());
        assertEquals("Use candidate", decisions.getFirst().comment());
        assertThrows(ConflictException.class, () -> transaction.execute(status ->
                service.decide(nextRecommendation, "ACCEPT", "Changed mind", "another-reviewer")));
        assertThrows(ConflictException.class, () -> transaction.execute(status ->
                service.decide(recommendationId, "ACCEPT", null, "reviewer")));
    }

    @Test
    void concurrentSubmissionsRecordExactlyOneDecision() throws Exception {
        UUID otherRecommendation = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_recommendations VALUES(?,?,?)", otherRecommendation, runId, "candidate@2");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = List.of(recommendationId, otherRecommendation).stream().map(id -> executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                try {
                    transaction.execute(status -> service.decide(id, "ACCEPT", null, "reviewer"));
                    return true;
                } catch (ConflictException expected) {
                    return false;
                }
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int accepted = 0;
            for (var future : futures) if (future.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_user_decisions", Integer.class));
        }
    }

    @Test
    void deferredChoiceCannotConsumeTheOnlyDecision() {
        assertThrows(ValidationException.class, () -> service.decide(recommendationId, "DEFER", null, "reviewer"));
        assertTrue(service.decisionsForRun(runId).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"RECOMMEND", "NOT_RECOMMEND"})
    void explicitCandidateDecisionDoesNotRequireSystemWinner(String choice) {
        jdbc.update("UPDATE benchmark_recommendations SET recommended_flow=NULL WHERE id=?", recommendationId);

        var saved = transaction.execute(status -> service.decide(recommendationId, choice, "Reviewed tie", "reviewer"));
        UUID nextRecommendation = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_recommendations VALUES(?,?,?)", nextRecommendation, runId, "candidate@2");

        var decisions = service.decisionsForRun(runId);
        assertEquals(1, decisions.size());
        assertEquals(saved.id(), decisions.getFirst().id());
        assertEquals(choice, decisions.getFirst().decision());
        assertNull(decisions.getFirst().recommendedFlow());
        assertThrows(ConflictException.class, () -> transaction.execute(status ->
                service.decide(nextRecommendation, "RECOMMEND", null, "reviewer")));
    }
}
