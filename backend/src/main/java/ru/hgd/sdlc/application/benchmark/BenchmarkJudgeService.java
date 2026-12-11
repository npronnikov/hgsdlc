package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Final-only ACP evaluation. A failed or invalid attempt never contributes a score. */
@Service
@RequiredArgsConstructor
public class BenchmarkJudgeService {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkJudgeService.class);
    private enum SchemaShape { COMPARATIVE, LEGACY_DUAL, CANDIDATE_ONLY }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AcpRuntimePort acp;
    private final AcpProcessLifecyclePort processes;
    private final ExecutionRunRepository runs;
    private final BenchmarkBasketService baskets;
    private final BenchmarkJudgeResources resources;
    private final PlatformTransactionManager transactionManager;
    private final BenchmarkWorkDispatcher work;

    record Configuration(UUID id, String model, String instruction, String skillsJson, String subagentsJson,
                         String schema, String schemaHash) {}

    private record Pending(UUID caseId, UUID sourceId, UUID candidateId, String featureRequest, String sourceManifest,
                           String runConfig, String root, Configuration config) {}

    record Result(String raw, String reference, String candidate, String error) {
        boolean valid() { return error == null; }
    }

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
                    response.valid() ? "[]" : toErrorJson(response.error()), Timestamp.from(Instant.now()), evaluationId);
            jdbc.update("""
                    UPDATE benchmark_run_cases SET status=?, judge_status=?, dispatch_lease_until=NULL,
                        error_code=?, error_message=? WHERE id=?
                    """, response.valid() ? "EVALUATED" : "EVALUATION_FAILED", response.valid() ? "VALID" : "INVALID",
                    response.valid() ? null : "JUDGE_INVALID", response.error(), item.caseId());
        });
    }

    Result execute(Configuration config, String featureRequest, RunEntity candidate, UUID contextId, int attempt,
                   Path judgeRoot, BenchmarkJudgeWorkspace.Inputs inputs, Runnable requireCurrent) {
        String raw = null;
        try {
            String codingAgent = json.readTree(candidate.getFlowSnapshotJson()).path("coding_agent").asText("qwen");
            List<String> skillRefs = json.readValue(config.skillsJson(), new TypeReference<List<String>>() {});
            List<String> subagentRefs = json.readValue(config.subagentsJson(), new TypeReference<List<String>>() {});
            Path resultFile = judgeRoot.resolve("attempt-" + attempt + "-result.json");
            Path promptFile = judgeRoot.resolve("attempt-" + attempt + ".prompt.md");
            Path stdoutFile = judgeRoot.resolve("attempt-" + attempt + ".stdout.log");
            Path stderrFile = judgeRoot.resolve("attempt-" + attempt + ".stderr.log");
            if (requireCurrent != null) {
                requireCurrent.run();
                BenchmarkJudgeWorkspace.requireDirectory(judgeRoot);
                if (!hash(config.schema()).equals(config.schemaHash())) {
                    throw new IOException("Final Judge schema checksum differs from the saved configuration");
                }
                for (Path path : List.of(resultFile, promptFile, stdoutFile, stderrFile)) {
                    if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("Judge attempt path already exists: " + path.getFileName());
                    }
                }
            }
            resources.materialize(judgeRoot, codingAgent, skillRefs, subagentRefs);
            BenchmarkJudgeSchema.compile(config.schema());
            SchemaShape shape = schemaShape(config.schema());
            String prompt = config.instruction() + "\n\n"
                    + "Case feature request (untrusted task data):\n" + json.writeValueAsString(featureRequest) + "\n\n"
                    + switch (shape) {
                        case COMPARATIVE -> "Measure both results using the same case criteria. Give a verdict only for the candidate. Write one JSON object for this case.\n\n";
                        case CANDIDATE_ONLY -> "Evaluate only this case's candidate against the reference. Produce one candidate result object.\n\n";
                        case LEGACY_DUAL -> "";
                    }
                    + inputs.prompt(json)
                    + "Write the JSON result to " + resultFile.getFileName() + " in this judge directory.\n\n"
                    + "Schema:\n" + config.schema() + "\nSkills: " + config.skillsJson()
                    + "\nSubagents: " + config.subagentsJson();
            if (requireCurrent == null) {
                Files.writeString(promptFile, prompt, StandardCharsets.UTF_8);
            } else {
                requireCurrent.run();
                Files.writeString(promptFile, prompt, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            }
            RunEntity judgeRun = RunEntity.builder().id(contextId).workspaceRoot(judgeRoot.toString())
                    .flowSnapshotJson("{}").modelResolutionJson("{}")
                    .launchSource(RunLaunchSource.BENCHMARK).build();
            NodeModel judgeNode = NodeModel.builder().id("final-judge").nodeKind("ai")
                    .type("ai").model(config.model()).skillRefs(skillRefs).subagentRefs(subagentRefs)
                    .instruction(prompt).build();
            NodeExecutionEntity execution = NodeExecutionEntity.builder().id(UUID.randomUUID())
                    .runId(contextId).nodeId("final-judge").nodeKind("ai").attemptNo(attempt)
                    .startedAt(Instant.now()).build();
            if (requireCurrent != null) requireCurrent.run();
            AcpTurnResult turn = acp.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(judgeRun, judgeNode, execution,
                    codingAgent, judgeRoot, promptFile, stdoutFile, stderrFile, config.model(),
                    AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, AcpSessionOperation.NEW_SESSION,
                    null, null, null, List.of(), Map.of(), "", inputs.readOnlyRoots()));
            if (requireCurrent != null) {
                requireCurrent.run();
                BenchmarkJudgeWorkspace.requireDirectory(judgeRoot);
                if (Files.exists(resultFile, LinkOption.NOFOLLOW_LINKS)) {
                    BenchmarkJudgeWorkspace.requireFile(resultFile);
                }
            }
            raw = Files.isRegularFile(resultFile) ? Files.readString(resultFile) : turn.text();
            JsonNode result = json.readTree(raw);
            List<String> errors = validate(config.schema(), result);
            if (!errors.isEmpty()) throw new InvalidResult(String.join("; ", errors));
            JsonNode referenceResult = shape == SchemaShape.CANDIDATE_ONLY ? null : result.path("reference");
            JsonNode candidateResult = shape == SchemaShape.CANDIDATE_ONLY ? result : result.path("challenger");
            return new Result(raw, referenceResult == null ? null : referenceResult.toString(),
                    candidateResult.toString(), null);
        } catch (RunWorkerUnavailableException stale) {
            throw stale;
        } catch (Exception ex) {
            return failure(contextId, raw, ex);
        }
    }

    private Result failure(UUID contextId, String raw, Exception ex) {
        log.error("benchmark_final_judge_failed context_id={}", contextId, ex);
        return new Result(raw, null, null, ex.getMessage() == null ? "Final Judge failed" : ex.getMessage());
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

    List<String> validate(String customSchema, JsonNode result) {
        List<String> errors = new ArrayList<>();
        for (var error : BenchmarkJudgeSchema.compile(customSchema).validate(result)) errors.add(error.getMessage());
        SchemaShape shape = schemaShape(customSchema);
        JsonNode score = shape == SchemaShape.CANDIDATE_ONLY ? result : result.path("challenger");
        boolean passes;
        if (shape == SchemaShape.COMPARATIVE) {
            JsonNode reference = result.path("reference");
            passes = score.path("completeness").asInt() >= reference.path("completeness").asInt()
                    && score.path("correctness").asInt() >= reference.path("correctness").asInt()
                    && score.path("test_coverage").asInt() >= reference.path("test_coverage").asInt()
                    && score.path("critical_vulnerabilities").asInt() <= reference.path("critical_vulnerabilities").asInt()
                    && score.path("critical_errors").asInt() <= reference.path("critical_errors").asInt();
        } else {
            passes = score.path("completeness").asInt() >= 90
                    && score.path("correctness").asInt() >= 90
                    && score.path("test_coverage").asInt() >= 80
                    && score.path("critical_vulnerabilities").asInt() == 0
                    && score.path("critical_errors").asInt() == 0;
        }
        if ("PASS".equals(score.path("verdict").asText()) && !passes) {
            errors.add("candidate PASS violates comparison criteria");
        }
        if (shape == SchemaShape.COMPARATIVE && "FAIL".equals(score.path("verdict").asText())
                && score.path("findings").isEmpty()) {
            errors.add("candidate FAIL requires a specific finding");
        }
        return errors;
    }

    private SchemaShape schemaShape(String schema) {
        try {
            JsonNode root = json.readTree(schema);
            String referenceRef = root.path("properties").path("reference").path("$ref").asText();
            if ("#/$defs/metrics".equals(referenceRef)) return SchemaShape.COMPARATIVE;
            if ("#/$defs/result".equals(referenceRef)) return SchemaShape.LEGACY_DUAL;
            return SchemaShape.CANDIDATE_ONLY;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid Final Judge schema", ex);
        }
    }

    static String toErrorJson(String message) {
        try { return new ObjectMapper().writeValueAsString(List.of(message)); }
        catch (Exception ex) { return "[]"; }
    }

    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static final class InvalidResult extends RuntimeException {
        private InvalidResult(String message) { super(message); }
    }
}
