package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.util.UUID;

@Service
public class BenchmarkReportService extends BenchmarkReportPublication {
    private final BenchmarkRecommendationDecision decisions;

    public BenchmarkReportService(JdbcTemplate jdbc, ObjectMapper json, BenchmarkRunService runs,
            PlatformTransactionManager transactionManager, BenchmarkJudgeDefaults judgeDefaults) {
        super(jdbc, json, runs, transactionManager, judgeDefaults);
        this.decisions = new BenchmarkRecommendationDecision(jdbc);
    }

    @Transactional
    public Decision decide(UUID recommendationId, String choice, String comment, String actor) {
        return decisions.decide(recommendationId, choice, comment, actor);
    }

    public UUID runIdForRecommendation(UUID recommendationId) {
        return decisions.runIdForRecommendation(recommendationId);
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
