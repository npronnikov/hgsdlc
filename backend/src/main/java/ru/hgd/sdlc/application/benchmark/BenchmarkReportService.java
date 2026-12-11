package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class BenchmarkReportService extends BenchmarkReportPublication {
    private final JdbcTemplate jdbc;

    public BenchmarkReportService(JdbcTemplate jdbc, ObjectMapper json, BenchmarkRunService runs,
            PlatformTransactionManager transactionManager, BenchmarkJudgeDefaults judgeDefaults) {
        super(jdbc, json, runs, transactionManager, judgeDefaults);
        this.jdbc = jdbc;
    }

    @Transactional
    public Decision decide(UUID recommendationId, String choice, String comment, String actor) {
        if (choice == null || !Set.of("RECOMMEND", "NOT_RECOMMEND", "ACCEPT", "REJECT").contains(choice)) {
            throw new ValidationException("Invalid benchmark decision");
        }
        UUID runId = runIdForRecommendation(recommendationId);
        // Serialize decisions across every recommendation version of the same run.
        jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, runId);
        if (!decisionsForRun(runId).isEmpty()) {
            throw new ConflictException("A user decision has already been recorded for this benchmark run");
        }
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        String recommendedFlow = jdbc.queryForObject(
                "SELECT recommended_flow FROM benchmark_recommendations WHERE id=?", String.class, recommendationId);
        jdbc.update("INSERT INTO benchmark_user_decisions(id, recommendation_id, decision, comment, decided_by, decided_at) VALUES(?,?,?,?,?,?)",
                id, recommendationId, choice, comment, actor, Timestamp.from(now));
        return new Decision(id, choice, comment, actor, now, recommendedFlow);
    }

    public UUID runIdForRecommendation(UUID recommendationId) {
        List<UUID> ids = jdbc.query("SELECT benchmark_run_id FROM benchmark_recommendations WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), recommendationId);
        if (ids.isEmpty()) throw new NotFoundException("Benchmark recommendation not found: " + recommendationId);
        return ids.getFirst();
    }

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean ownerSchemaEnabled;

    @Scheduled(fixedDelayString = "${benchmark.comparison-interval-ms:10000}",
            initialDelayString = "${benchmark.comparison-initial-delay-ms:25000}")
    public void compareCompleted() {
        // Schema v2 publication requires the calendar leader's transaction guard.
        if (ownerSchemaEnabled) {
            return;
        }
        compareCompletedWithoutLeader();
    }
}
