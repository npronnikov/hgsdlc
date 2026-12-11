package ru.hgd.sdlc.application.benchmark;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStopReason;

import java.util.List;
import java.util.UUID;

@Repository
public class OwnedBenchmarkShutdownRepository {
    private static final List<String> ACTIVE_CASE_STATES = List.of(
            "PENDING", "PREPARING", "RUNNING", "ASSISTANCE_REQUIRED", "EVIDENCE_PENDING", "EVIDENCE_COLLECTING", "JUDGING");
    private static final List<String> ACTIVE_RUN_STATES = RunStatus.activeStatuses().stream().map(Enum::name).toList();
    private static final String CANDIDATE_STOPPED = """
            NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = c.candidate_run_id AND r.status IN (:activeRuns))
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final WorkerRegistryRepository registry;

    public OwnedBenchmarkShutdownRepository(NamedParameterJdbcTemplate jdbc, WorkerRegistryRepository registry) {
        this.jdbc = jdbc;
        this.registry = registry;
    }

    public record Case(UUID id, UUID benchmarkId) {}

    public List<Case> findReadyToCancel(Identity owner, int limit) {
        return jdbc.query("""
                SELECT c.id, c.benchmark_run_id FROM benchmark_run_cases c
                JOIN benchmark_runs b ON b.id = c.benchmark_run_id
                WHERE c.worker_id = :workerId AND b.status = 'RUNNING' AND c.status IN (:activeCases)
                    AND %s
                ORDER BY c.id LIMIT :limit
                """.formatted(CANDIDATE_STOPPED), parameters(owner).addValue("limit", limit),
                (row, index) -> new Case(row.getObject("id", UUID.class), row.getObject("benchmark_run_id", UUID.class)));
    }

    public boolean hasActiveCases(Identity owner) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id = c.benchmark_run_id
                    WHERE c.worker_id = :workerId AND b.status = 'RUNNING' AND c.status IN (:activeCases))
                """, parameters(owner), Boolean.class));
    }

    /** The caller has stopped and confirmed the processes and file writers for this case. */
    @Transactional
    public void cancel(Identity owner, Case item) {
        var args = parameters(owner).addValue("caseId", item.id()).addValue("benchmarkId", item.benchmarkId());
        if (!registry.lockOperatorShutdown(owner) || jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id = :benchmarkId AND status = 'RUNNING' FOR UPDATE
                """, args, UUID.class).isEmpty()) {
            return;
        }
        RunStopReason reason = RunStopReason.WORKER_OPERATOR_SHUTDOWN;
        int closed = jdbc.update("""
                UPDATE benchmark_run_cases c
                SET status = 'CANCELLED', error_code = :reason, error_message = :message,
                    candidate_status = COALESCE((SELECT r.status FROM runs r WHERE r.id = c.candidate_run_id),
                        c.candidate_status),
                    judge_status = CASE WHEN c.judge_status = 'RUNNING' THEN 'INTERRUPTED' ELSE c.judge_status END,
                    finished_at = clock_timestamp(), dispatch_token = NULL, dispatch_lease_until = NULL,
                    resource_version = resource_version + 1
                WHERE c.id = :caseId AND c.benchmark_run_id = :benchmarkId AND c.worker_id = :workerId
                    AND c.status IN (:activeCases) AND %s
                """.formatted(CANDIDATE_STOPPED), args.addValue("reason", reason.name()).addValue("message", reason.message()));
        if (closed == 1) {
            jdbc.update("""
                    UPDATE benchmark_evaluations SET status = 'INTERRUPTED',
                        validation_errors_json = :errors, finished_at = clock_timestamp()
                    WHERE run_case_id = :caseId AND status = 'RUNNING'
                    """, args.addValue("errors", BenchmarkJudgeService.toErrorJson(reason.message())));
            OwnedBenchmarkDispatchRepository.finishParentIfTerminal(jdbc.getJdbcTemplate(), item.benchmarkId());
        }
    }

    private MapSqlParameterSource parameters(Identity owner) {
        return new MapSqlParameterSource("workerId", owner.workerId()).addValue("activeCases", ACTIVE_CASE_STATES)
                .addValue("activeRuns", ACTIVE_RUN_STATES);
    }
}
