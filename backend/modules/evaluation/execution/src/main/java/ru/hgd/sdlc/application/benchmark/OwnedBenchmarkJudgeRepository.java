package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkJudgeRepository {
    private static final String READY = """
            c.status='JUDGING' AND (c.judge_status='PENDING'
                OR (c.judge_status='RUNNING' AND c.dispatch_lease_until <= clock_timestamp()))
            """;
    private static final String CURRENT = """
            c.id=? AND c.benchmark_run_id=? AND c.worker_id=? AND c.dispatch_token=?
            AND c.status='JUDGING' AND c.judge_status='RUNNING' AND c.dispatch_lease_until > clock_timestamp()
            """;

    private final JdbcTemplate jdbc;
    private final WorkerRegistryRepository registry;

    record Pending(UUID caseId, UUID benchmarkId) {}

    record Evidence(String root, String manifest, String hash) {}

    record Claim(Pending pending, Identity owner, UUID token, int ordinal, UUID sourceId, UUID candidateId,
                 UUID projectId, String featureRequest, String sourceManifest, String runConfig,
                 Evidence evidence, BenchmarkJudgeConfiguration config) {
        UUID caseId() { return pending.caseId(); }
        UUID benchmarkId() { return pending.benchmarkId(); }
    }

    record Attempt(UUID id, int number) {}

    List<Pending> pending(String workerId) {
        return jdbc.query("""
                SELECT c.id, r.id FROM benchmark_run_cases c JOIN benchmark_runs r ON r.id=c.benchmark_run_id
                WHERE c.worker_id=? AND r.status='RUNNING' AND
                """ + READY + " ORDER BY r.started_at, c.ordinal, c.id",
                (rs, row) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), workerId);
    }

    @Transactional
    public Optional<Claim> claim(Pending requested, Identity owner) {
        if (!lockOwnerAndParent(requested.benchmarkId(), owner)) {
            return Optional.empty();
        }
        UUID token = UUID.randomUUID();
        var rows = jdbc.query("""
                SELECT c.ordinal, CASE WHEN c.source_run_id=c.source_run_uuid THEN c.source_run_id END AS source_run_id,
                    CASE WHEN c.candidate_run_id=c.candidate_run_uuid THEN c.candidate_run_id END AS candidate_run_id,
                    c.feature_request, c.source_manifest_json,
                    b.project_id, b.config_json, b.catalog_snapshot_json, e.root_path, e.manifest_json, e.manifest_sha256,
                    j.id AS config_id, j.model, j.instruction, j.skills_json, j.subagents_json, j.schema_json, j.schema_hash
                FROM benchmark_run_cases c JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                JOIN benchmark_judge_configs j ON j.id=b.judge_config_id
                LEFT JOIN benchmark_case_evidence e ON e.run_case_id=c.id
                WHERE c.id=? AND c.benchmark_run_id=? AND c.worker_id=? AND
                """ + READY + " FOR UPDATE OF c", (rs, row) -> new Claim(requested, owner, token, rs.getInt("ordinal"),
                rs.getObject("source_run_id", UUID.class), rs.getObject("candidate_run_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getString("feature_request"), rs.getString("source_manifest_json"),
                rs.getString("config_json"),
                new Evidence(rs.getString("root_path"), rs.getString("manifest_json"), rs.getString("manifest_sha256")),
                new BenchmarkJudgeConfiguration(rs.getObject("config_id", UUID.class), rs.getString("model"),
                        rs.getString("instruction"), rs.getString("skills_json"), rs.getString("subagents_json"),
                        rs.getString("schema_json"), rs.getString("schema_hash"), requested.benchmarkId(),
                        rs.getString("catalog_snapshot_json"))),
                requested.caseId(), requested.benchmarkId(), owner.workerId());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        jdbc.update("""
                UPDATE benchmark_evaluations SET status='INTERRUPTED',
                    validation_errors_json='["Judge process interrupted"]', finished_at=clock_timestamp()
                WHERE run_case_id=? AND status='RUNNING'
                """, requested.caseId());
        jdbc.update("""
                UPDATE benchmark_run_cases SET judge_status='RUNNING', dispatch_token=?,
                    dispatch_lease_until=clock_timestamp() + interval '2 hours', resource_version=resource_version+1
                WHERE id=?
                """, token, requested.caseId());
        return Optional.of(rows.getFirst());
    }

    boolean isCurrent(Claim claim) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM benchmark_run_cases c
                    JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                    JOIN run_workers w ON w.worker_id=c.worker_id
                    WHERE b.status='RUNNING' AND w.state='READY' AND w.incarnation_id=? AND
                """ + CURRENT + ")", Boolean.class, claim.owner().incarnationId(),
                claim.caseId(), claim.benchmarkId(), claim.owner().workerId(), claim.token()));
    }

    @Transactional
    public Attempt startAttempt(Claim claim) {
        lockClaim(claim);
        int nextAttempt = jdbc.queryForObject("""
                SELECT COALESCE(MAX(attempt_no),0)+1 FROM benchmark_evaluations WHERE run_case_id=?
                """, Integer.class, claim.caseId());
        var attempt = new Attempt(UUID.randomUUID(), nextAttempt);
        var config = claim.config();
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id, run_case_id, judge_config_id, attempt_no, status, schema_hash,
                    model, instruction_hash, skills_json, subagents_json, created_at)
                VALUES(?,?,?,?,'RUNNING',?,?,?,?,?,clock_timestamp())
                """, attempt.id(), claim.caseId(), config.id(), attempt.number(), config.schemaHash(), config.model(),
                ChecksumUtil.sha256(config.instruction()), config.skillsJson(), config.subagentsJson());
        return attempt;
    }

    @Transactional
    public void evidenceFailed(Claim claim, Attempt attempt, String reason) {
        boolean inputsStillLinked = lockClaim(claim);
        discardAttempt(claim, attempt, inputsStillLinked ? reason : "Source or candidate Run explicitly purged");
    }

    private void discardAttempt(Claim claim, Attempt attempt, String reason) {
        if (attempt != null) {
            int interrupted = jdbc.update("""
                    UPDATE benchmark_evaluations SET status='INTERRUPTED', validation_errors_json=?,
                        finished_at=clock_timestamp()
                    WHERE id=? AND run_case_id=? AND status='RUNNING'
                    """, BenchmarkEvaluationErrors.toErrorJson(reason), attempt.id(), claim.caseId());
            if (interrupted != 1) {
                throw stale();
            }
        }
        markEvidenceFailed(claim, reason);
    }

    private void markEvidenceFailed(Claim claim, String reason) {
        int updated = jdbc.update("""
                UPDATE benchmark_run_cases c SET status='EVIDENCE_FAILED', judge_status='NOT_RUN',
                    error_code='EVIDENCE_FAILED', error_message=?, availability_status='UNAVAILABLE',
                    health_reason=?, health_checked_at=clock_timestamp(), finished_at=clock_timestamp(),
                    dispatch_token=NULL, dispatch_lease_until=NULL, resource_version=resource_version+1
                WHERE
                """ + CURRENT, reason, reason, claim.caseId(), claim.benchmarkId(), claim.owner().workerId(), claim.token());
        finishCase(claim, updated);
    }

    @Transactional
    public void finish(Claim claim, Attempt attempt, BenchmarkJudgeResult result) {
        if (!lockClaim(claim)) {
            discardAttempt(claim, attempt, "Source or candidate Run explicitly purged");
            return;
        }
        int evaluation = jdbc.update("""
                UPDATE benchmark_evaluations SET status=?, raw_response=?, reference_result_json=?,
                    challenger_result_json=?, validation_errors_json=?, finished_at=clock_timestamp()
                WHERE id=? AND run_case_id=? AND status='RUNNING'
                """, result.valid() ? "VALID" : "INVALID", result.raw(), result.reference(), result.candidate(),
                result.valid() ? "[]" : BenchmarkEvaluationErrors.toErrorJson(result.error()), attempt.id(), claim.caseId());
        if (evaluation != 1) {
            throw stale();
        }
        int updated = jdbc.update("""
                UPDATE benchmark_run_cases c SET status=?, judge_status=?, error_code=?, error_message=?,
                    availability_status='HEALTHY', health_reason=NULL, health_checked_at=clock_timestamp(),
                    finished_at=clock_timestamp(), dispatch_token=NULL, dispatch_lease_until=NULL, resource_version=resource_version+1
                WHERE
                """ + CURRENT, result.valid() ? "EVALUATED" : "EVALUATION_FAILED", result.valid() ? "VALID" : "INVALID",
                result.valid() ? null : "JUDGE_INVALID", result.error(),
                claim.caseId(), claim.benchmarkId(), claim.owner().workerId(), claim.token());
        finishCase(claim, updated);
    }

    private void finishCase(Claim claim, int updated) {
        if (updated != 1) {
            throw stale();
        }
        BenchmarkRunCompletion.finishParentIfTerminal(jdbc, claim.benchmarkId());
    }

    private boolean lockClaim(Claim claim) {
        if (!lockOwnerAndParent(claim.benchmarkId(), claim.owner())) {
            throw stale();
        }
        var rows = jdbc.queryForList("""
                SELECT c.source_run_id=? AND c.candidate_run_id=? FROM benchmark_run_cases c WHERE
                """ + CURRENT + " FOR UPDATE", Boolean.class, claim.sourceId(), claim.candidateId(),
                claim.caseId(), claim.benchmarkId(), claim.owner().workerId(), claim.token());
        if (rows.isEmpty()) {
            throw stale();
        }
        return Boolean.TRUE.equals(rows.getFirst());
    }

    private boolean lockOwnerAndParent(UUID benchmarkId, Identity owner) {
        return registry.lockReadyIncarnations(Set.of(owner)) && !jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id=? AND status='RUNNING' FOR UPDATE
                """, UUID.class, benchmarkId).isEmpty();
    }

    private static RunWorkerUnavailableException stale() {
        return new RunWorkerUnavailableException("The benchmark Judge claim is no longer current");
    }
}
