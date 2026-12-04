package ru.hgd.sdlc.worker.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.worker.application.port.out.GateReviewRepositoryPort;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateReview.Role;
import ru.hgd.sdlc.worker.domain.GateReview.Start;
import ru.hgd.sdlc.worker.domain.GateReview.Vote;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.LabException;

@Repository
public class GateReviewRepositoryAdapter implements GateReviewRepositoryPort {
    private final JdbcTemplate jdbc;

    public GateReviewRepositoryAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @Override
    public GateReview view(UUID gate) {
        return get(gate, false);
    }

    @Override
    public GateReview get(UUID gate, boolean lock) {
        GateReview cycle = jdbc.query("""
                SELECT g.*, c.id AS cycle_id, c.version AS cycle_version, c.state AS cycle_state,
                       c.initial_verdict, c.comment, c.instruction, c.review_comments_included
                FROM lab_runtime.gate_instances g LEFT JOIN lab_runtime.gate_review_cycles c ON g.id=c.gate_id
                WHERE g.id=?
                """ + (lock ? " AND c.id IS NOT NULL FOR UPDATE OF g" : ""), (rs, n) -> {
            String verdict = rs.getString("initial_verdict");
            return new GateReview(rs.getObject("cycle_id", UUID.class), GateRepositoryAdapter.map(rs, n),
                    rs.getLong("cycle_version"), rs.getString("cycle_state"),
                    verdict == null ? null : Decision.valueOf(verdict), rs.getString("comment"),
                    rs.getString("instruction"), rs.getBoolean("review_comments_included"), List.of());
        }, gate).stream().findFirst()
                .orElseThrow(() -> LabException.missing(lock ? "Review cycle not found" : "Gate not found"));
        if (cycle.id() == null) return cycle;
        List<Vote> votes = jdbc.query("""
                SELECT role_name,actor,decision,reason FROM lab_runtime.gate_review_votes
                WHERE cycle_id=? ORDER BY role_name
                """, (rs, n) -> new Vote(Role.valueOf(rs.getString(1)), rs.getString(2),
                Decision.valueOf(rs.getString(3)), rs.getString(4)), cycle.id());
        return new GateReview(cycle.id(), cycle.gate(), cycle.version(), cycle.state(), cycle.initialVerdict(),
                cycle.comment(), cycle.instruction(), cycle.reviewCommentsIncluded(), votes);
    }

    @Override
    public void open(UUID id, UUID gate, Start start) {
        jdbc.update("""
                INSERT INTO lab_runtime.gate_review_cycles(id,gate_id,initial_verdict,comment,instruction,review_comments_included)
                VALUES (?,?,?,?,?,?)
                """, id, gate, start.initialVerdict().name(), start.comment(), start.instruction(), start.reviewCommentsIncluded());
        jdbc.update("UPDATE lab_runtime.gate_instances SET status='REVIEW',version=version+1 WHERE id=?", gate);
    }

    @Override
    public void vote(UUID cycle, Vote vote) {
        jdbc.update("""
                INSERT INTO lab_runtime.gate_review_votes(cycle_id,role_name,actor,decision,reason) VALUES (?,?,?,?,?)
                """, cycle, vote.role().name(), vote.actor(), vote.decision().name(), vote.reason());
        jdbc.update("UPDATE lab_runtime.gate_review_cycles SET version=version+1 WHERE id=?", cycle);
    }

    @Override
    public void finish(UUID cycle, boolean matched) {
        jdbc.update("UPDATE lab_runtime.gate_review_cycles SET state=? WHERE id=?",
                matched ? "COMPLETED" : "RETURNED_TO_ASSIGNEE", cycle);
    }

    @Override
    public void cancel(UUID gate) {
        jdbc.update("UPDATE lab_runtime.gate_review_cycles SET state='CANCELLED' WHERE gate_id=? AND state='OPEN'", gate);
    }
}
