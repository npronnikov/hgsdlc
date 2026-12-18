package ru.hgd.sdlc.application.benchmark;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

/** Relational scope and authorization for judge-log reads. */
public class BenchmarkJudgeLogLookup {
    private final JdbcTemplate jdbc;
    private final ProjectAccess authorization;

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean ownerSchemaEnabled;

    public BenchmarkJudgeLogLookup(JdbcTemplate jdbc, @Qualifier("projectAuthorization") ProjectAccess authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    public record Location(String root, int attempt, String status, String workerId, int ordinal, UUID projectId) {}

    public boolean ownerSchemaEnabled() {
        return ownerSchemaEnabled;
    }

    public void requireBenchmarkView(UUID runId, User actor) {
        var projects = jdbc.query("SELECT project_id FROM benchmark_runs WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), runId);
        if (projects.isEmpty()) {
            throw new NotFoundException("Benchmark Run not found: " + runId);
        }
        authorization.requireProjectView(projects.getFirst(), actor);
    }

    public Location locateAuthorized(UUID runId, UUID caseId, UUID evaluationId, String source, long offset, User actor) {
        var location = locate(runId, caseId, evaluationId, source, offset);
        authorization.requireProjectView(location.projectId(), actor);
        return location;
    }

    public Location locate(UUID runId, UUID caseId, UUID evaluationId, String source, long offset) {
        validate(source, offset);
        String ownedFields = ownerSchemaEnabled ? ", run_case.worker_id, run_case.ordinal, benchmark.project_id" : "";
        String ownedJoin = ownerSchemaEnabled ? "JOIN benchmark_runs benchmark ON benchmark.id=run_case.benchmark_run_id" : "";
        List<Location> locations = jdbc.query("""
                SELECT evidence.root_path, evaluation.attempt_no, evaluation.status%s
                FROM benchmark_evaluations evaluation
                JOIN benchmark_run_cases run_case ON run_case.id=evaluation.run_case_id
                JOIN benchmark_case_evidence evidence ON evidence.run_case_id=run_case.id
                %s
                WHERE run_case.benchmark_run_id=? AND run_case.id=? AND evaluation.id=?
                """.formatted(ownedFields, ownedJoin), (rs, row) -> new Location(rs.getString(1), rs.getInt(2), rs.getString(3),
                ownerSchemaEnabled ? rs.getString(4) : null, ownerSchemaEnabled ? rs.getInt(5) : 0,
                ownerSchemaEnabled ? rs.getObject(6, UUID.class) : null), runId, caseId, evaluationId);
        if (locations.isEmpty()) throw new NotFoundException("Judge evaluation not found: " + evaluationId);
        return locations.getFirst();
    }

    private static void validate(String source, long offset) {
        if (!"stdout".equals(source) && !"stderr".equals(source)) {
            throw new ValidationException("Judge log source must be stdout or stderr");
        }
        if (offset < 0) throw new ValidationException("Judge log offset must be non-negative");
    }
}
