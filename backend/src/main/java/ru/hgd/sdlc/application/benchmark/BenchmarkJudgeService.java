package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** Final-only ACP evaluation. A failed or invalid attempt never contributes a score. */
@Service
public class BenchmarkJudgeService extends BenchmarkJudgeExecution {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AcpProcessLifecyclePort processes;
    private final ExecutionRunRepository runs;
    private final BenchmarkBasketService baskets;
    private final PlatformTransactionManager transactionManager;
    private final BenchmarkWorkDispatcher work;

    public BenchmarkJudgeService(JdbcTemplate jdbc, ObjectMapper json, AcpRuntimePort acp,
            AcpProcessLifecyclePort processes, ExecutionRunRepository runs, BenchmarkBasketService baskets,
            BenchmarkJudgeResources resources, PlatformTransactionManager transactionManager, BenchmarkWorkDispatcher work) {
        super(json, acp, resources);
        this.jdbc = jdbc;
        this.json = json;
        this.processes = processes;
        this.runs = runs;
        this.baskets = baskets;
        this.transactionManager = transactionManager;
        this.work = work;
    }

    private record Pending(UUID caseId, UUID sourceId, UUID candidateId, String featureRequest, String sourceManifest,
                           String runConfig, String root, Configuration config) {}

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean ownerSchemaEnabled;

    private ObjectProvider<BenchmarkCaseOwnership> caseOwnership;

    @Autowired
    void setCaseOwnership(ObjectProvider<BenchmarkCaseOwnership> caseOwnership) {
        this.caseOwnership = caseOwnership;
    }

    @Scheduled(fixedDelayString = "${benchmark.judge-interval-ms:10000}",
            initialDelayString = "${benchmark.judge-initial-delay-ms:22000}")
    public void judgePending() {
        if (ownerSchemaEnabled) {
            return;
        }
        for (UUID stale : jdbc.query("SELECT id FROM benchmark_run_cases WHERE status='JUDGING' AND judge_status='RUNNING' AND dispatch_lease_until < ?",
                (rs, row) -> rs.getObject(1, UUID.class), Timestamp.from(Instant.now()))) {
            new TransactionTemplate(transactionManager).executeWithoutResult(ignored -> {
                if (jdbc.query("SELECT id FROM benchmark_run_cases WHERE id=? AND status='JUDGING' AND judge_status='RUNNING' AND dispatch_lease_until < ? FOR UPDATE",
                        (rs, row) -> rs.getObject(1, UUID.class), stale, Timestamp.from(Instant.now())).isEmpty()) return;
                jdbc.update("UPDATE benchmark_evaluations SET status='INTERRUPTED', validation_errors_json='[\"Judge process interrupted\"]', finished_at=? WHERE run_case_id=? AND status='RUNNING'",
                        Timestamp.from(Instant.now()), stale);
                jdbc.update("UPDATE benchmark_run_cases SET judge_status='PENDING', dispatch_token=NULL, dispatch_lease_until=NULL WHERE id=?", stale);
            });
        }
        List<Pending> pending = jdbc.query("""
                SELECT c.id, c.source_run_id, c.candidate_run_id, c.feature_request, c.source_manifest_json,
                       r.config_json, j.id AS config_id, e.root_path,
                       j.model, j.instruction, j.skills_json, j.subagents_json, j.schema_json, j.schema_hash
                FROM benchmark_run_cases c JOIN benchmark_runs r ON r.id=c.benchmark_run_id
                     JOIN benchmark_judge_configs j ON j.id=r.judge_config_id
                     JOIN benchmark_case_evidence e ON e.run_case_id=c.id
                WHERE c.status='JUDGING' AND c.judge_status='PENDING' AND r.status='RUNNING'
                ORDER BY r.started_at, c.ordinal
                """, (rs, row) -> new Pending(rs.getObject("id", UUID.class),
                rs.getObject("source_run_id", UUID.class), rs.getObject("candidate_run_id", UUID.class),
                rs.getString("feature_request"),
                rs.getString("source_manifest_json"), rs.getString("config_json"), rs.getString("root_path"),
                new Configuration(rs.getObject("config_id", UUID.class), rs.getString("model"),
                        rs.getString("instruction"), rs.getString("skills_json"), rs.getString("subagents_json"),
                        rs.getString("schema_json"), rs.getString("schema_hash"))));
        processes.setBenchmarkJudgePending(!pending.isEmpty());
        for (Pending item : pending) {
            work.submit(item.caseId(), true, () -> {
                UUID evaluationId = UUID.randomUUID();
                if (!processes.reserveBenchmarkSlot(evaluationId)) return;
                try {
                    UUID token = UUID.randomUUID();
                    int claimed = jdbc.update("UPDATE benchmark_run_cases SET judge_status='RUNNING', dispatch_token=?, dispatch_lease_until=? WHERE id=? AND status='JUDGING' AND judge_status='PENDING'",
                            token, Timestamp.from(Instant.now().plus(2, ChronoUnit.HOURS)), item.caseId());
                    if (claimed == 1) evaluate(item, token, evaluationId);
                } finally {
                    processes.releaseBenchmarkSlot(evaluationId);
                }
            });
        }
    }

    @org.springframework.transaction.annotation.Transactional
    public void retry(UUID caseId) {
        List<UUID> benchmarkIds = jdbc.query("SELECT benchmark_run_id FROM benchmark_run_cases WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), caseId);
        if (benchmarkIds.isEmpty()) throw new ru.hgd.sdlc.domain.shared.NotFoundException("Benchmark case not found: " + caseId);
        UUID benchmarkId = benchmarkIds.getFirst();
        if (ownerSchemaEnabled) {
            String workerId = jdbc.queryForList("SELECT worker_id FROM benchmark_run_cases WHERE id=? AND worker_id IS NOT NULL",
                    String.class, caseId).stream().findFirst()
                    .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException("Benchmark case not found: " + caseId));
            caseOwnership.getObject().lockReadyWorker(workerId);
        }
        if (jdbc.queryForList("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, benchmarkId).isEmpty()) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Benchmark case not found: " + caseId);
        }
        int updated = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status=CASE WHEN status='EVIDENCE_FAILED' THEN 'EVIDENCE_PENDING' ELSE 'JUDGING' END,
                    judge_status=CASE WHEN status='EVIDENCE_FAILED' THEN 'NOT_RUN' ELSE 'PENDING' END,
                    dispatch_token=NULL, dispatch_lease_until=NULL, error_code=NULL, error_message=NULL,
                    health_reason=NULL, health_checked_at=NULL, resource_version=resource_version+1
                WHERE id=? AND (status='EVIDENCE_FAILED' OR (status IN ('EVALUATION_FAILED','EVALUATED') AND EXISTS
                    (SELECT 1 FROM benchmark_case_evidence e WHERE e.run_case_id=benchmark_run_cases.id)))
                  AND source_run_id IS NOT NULL AND candidate_run_id IS NOT NULL
                """, caseId);
        if (updated != 1) throw new ru.hgd.sdlc.domain.shared.ConflictException("Evaluation retry requires a failed preparation or completed evaluation and available source and candidate Runs");
        jdbc.update("UPDATE benchmark_runs SET status='RUNNING', finished_at=NULL, resource_version=resource_version+1 WHERE id=?",
                benchmarkId);
    }

    private void evaluate(Pending item, UUID token, UUID evaluationId) {
        try {
            if (item.sourceId() == null || item.candidateId() == null) {
                throw new IllegalStateException("Source or candidate Run was explicitly purged");
            }
            List<String> aliases = json.convertValue(json.readTree(item.runConfig()).path("repository_aliases"),
                    json.getTypeFactory().constructCollectionType(List.class, String.class));
            var health = baskets.health(item.sourceId(), aliases);
            String changeReason = baskets.manifestChangeReason(item.sourceManifest(), health);
            if (changeReason != null) {
                throw new IllegalStateException("Source Run health changed: " + changeReason);
            }
            if (!withClaim(item.caseId(), token, () -> jdbc.update("UPDATE benchmark_run_cases SET availability_status='HEALTHY', health_reason=NULL, health_checked_at=? WHERE id=?",
                    Timestamp.from(health.checkedAt()), item.caseId()))) return;
        } catch (Exception ex) {
            String reason = ex.getMessage() == null || ex.getMessage().isBlank() ? "Evidence availability check failed" : ex.getMessage();
            withClaim(item.caseId(), token, () -> jdbc.update("""
                    UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', judge_status='NOT_RUN',
                        error_code='EVIDENCE_FAILED', error_message=?, availability_status='UNAVAILABLE',
                        health_reason=?, health_checked_at=?, dispatch_token=NULL, dispatch_lease_until=NULL
                    WHERE id=?
                    """, reason, reason, Timestamp.from(Instant.now()), item.caseId()));
            return;
        }
        int[] nextAttempt = new int[1];
        if (!withClaim(item.caseId(), token, () -> {
            nextAttempt[0] = jdbc.queryForObject("SELECT COALESCE(MAX(attempt_no),0)+1 FROM benchmark_evaluations WHERE run_case_id=?",
                    Integer.class, item.caseId());
            var config = item.config();
            jdbc.update("INSERT INTO benchmark_evaluations(id, run_case_id, judge_config_id, attempt_no, status, schema_hash, model, instruction_hash, skills_json, subagents_json, created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    evaluationId, item.caseId(), config.id(), nextAttempt[0], "RUNNING", config.schemaHash(), config.model(),
                    hash(config.instruction()), config.skillsJson(), config.subagentsJson(), Timestamp.from(Instant.now()));
        })) return;
        Result result;
        try {
            RunEntity candidate = runs.findById(item.candidateId())
                    .orElseThrow(() -> new IllegalStateException("Candidate Run was explicitly purged"));
            Path root = Path.of(item.root());
            var inputs = BenchmarkJudgeWorkspace.prepare(root, json);
            result = execute(item.config(), item.featureRequest(), candidate, evaluationId, nextAttempt[0],
                    root.resolve("judge"), inputs, null);
        } catch (Exception ex) {
            result = failure(item.caseId(), null, ex);
        }
        Result response = result;
        withClaim(item.caseId(), token, () -> {
            jdbc.update("""
                    UPDATE benchmark_evaluations SET status=?, raw_response=?, reference_result_json=?,
                        challenger_result_json=?, validation_errors_json=?, finished_at=? WHERE id=?
                    """, response.valid() ? "VALID" : "INVALID", response.raw(), response.reference(), response.candidate(),
                    response.valid() ? "[]" : BenchmarkEvaluationErrors.toErrorJson(response.error()), Timestamp.from(Instant.now()), evaluationId);
            jdbc.update("""
                    UPDATE benchmark_run_cases SET status=?, judge_status=?, dispatch_lease_until=NULL,
                        error_code=?, error_message=? WHERE id=?
                    """, response.valid() ? "EVALUATED" : "EVALUATION_FAILED", response.valid() ? "VALID" : "INVALID",
                    response.valid() ? null : "JUDGE_INVALID", response.error(), item.caseId());
        });
    }

    /** Fence a late worker and atomically publish its evaluation and case status. */
    private boolean withClaim(UUID caseId, UUID token, Runnable update) {
        return Boolean.TRUE.equals(new TransactionTemplate(transactionManager)
                .execute(ignored -> {
                    if (jdbc.query("SELECT id FROM benchmark_run_cases WHERE id=? AND dispatch_token=? AND status='JUDGING' AND judge_status='RUNNING' FOR UPDATE",
                            (rs, row) -> rs.getObject(1, UUID.class), caseId, token).isEmpty()) return false;
                    update.run();
                    return true;
                }));
    }

}
