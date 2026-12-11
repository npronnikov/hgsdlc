package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries.Decision;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RequiredArgsConstructor
public class BenchmarkRecommendationDecision {
    private final JdbcTemplate jdbc;

    @Transactional
    public Decision decide(UUID recommendationId, String choice, String comment, String actor) {
        if (choice == null || !Set.of("RECOMMEND", "NOT_RECOMMEND", "ACCEPT", "REJECT").contains(choice)) {
            throw new ValidationException("Invalid benchmark decision");
        }
        UUID runId = runIdForRecommendation(recommendationId);
        // Serialize decisions across every recommendation version of the same run.
        jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, runId);
        if (!decisionsForRun(jdbc, runId).isEmpty()) {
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

    static List<Decision> decisionsForRun(JdbcTemplate jdbc, UUID runId) {
        return jdbc.query("""
                SELECT d.id, d.decision, d.comment, d.decided_by, d.decided_at, r.recommended_flow
                FROM benchmark_user_decisions d JOIN benchmark_recommendations r ON r.id=d.recommendation_id
                WHERE r.benchmark_run_id=? ORDER BY d.decided_at DESC, d.id DESC LIMIT 1
                """, (rs, row) -> new Decision(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getString(6)), runId);
    }
}
