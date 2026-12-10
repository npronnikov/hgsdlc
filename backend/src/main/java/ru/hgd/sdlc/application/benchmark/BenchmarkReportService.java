package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkReportService {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkReportService.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BenchmarkRunService runs;
    private final PlatformTransactionManager transactionManager;
    private final BenchmarkJudgeDefaults judgeDefaults;

    public record Evaluation(UUID id, UUID caseId, int attempt, String status, String schemaHash,
                             JsonNode reference, JsonNode challenger, List<String> errors, Instant createdAt) {}
    public record Recommendation(UUID id, UUID snapshotId, String flow, String reason, Instant createdAt) {}
    public record Decision(UUID id, String decision, String comment, String actor, Instant at, String recommendedFlow) {}
    public record JudgeConfig(String name, String model, String instruction, String additionalInstruction,
                              JsonNode skills, JsonNode subagents, String schemaJson,
                              String additionalSchemaJson, String schemaHash) {}
    public record TokenUsagePair(JsonNode reference, JsonNode challenger) {}
    public record CaseDetail(BenchmarkRunService.CaseView data, JsonNode evidenceManifest,
                             JsonNode processMetrics, TokenUsagePair tokenUsage,
                             String evidenceRoot, List<Evaluation> evaluations) {}
    public record Report(BenchmarkRunService.RunView run, JsonNode summary, Recommendation recommendation,
                         List<Decision> decisions, List<Evaluation> evaluations, JudgeConfig judge) {}
    record RecommendationChoice(String flow, String reason) {}
    private record PreviousComparison(String evaluationIdsJson, UUID recommendationId, String recommendedFlow) {}
    private record PublishedComparison(JsonNode summary, Recommendation recommendation) {}

    public Report get(UUID runId) {
        var run = runs.get(runId);
        PublishedComparison published = jdbc.query("""
                SELECT s.summary_json, s.id, r.id, r.recommended_flow, r.reason, r.created_at
                FROM benchmark_comparison_snapshots s
                LEFT JOIN benchmark_recommendations r ON r.comparison_snapshot_id=s.id
                WHERE s.benchmark_run_id=? ORDER BY s.version_no DESC LIMIT 1
                """, (rs, row) -> {
            UUID recommendationId = rs.getObject(3, UUID.class);
            Recommendation recommendation = recommendationId == null ? null : new Recommendation(
                    recommendationId, rs.getObject(2, UUID.class), rs.getString(4), rs.getString(5),
                    rs.getTimestamp(6).toInstant());
            return new PublishedComparison(parse(rs.getString(1)), recommendation);
        }, runId).stream().findFirst().orElse(new PublishedComparison(null, null));
        List<Decision> decisions = decisionsForRun(runId);
        List<Evaluation> evaluations = jdbc.query("""
                SELECT e.id, e.run_case_id, e.attempt_no, e.status, e.schema_hash,
                       e.reference_result_json, e.challenger_result_json, e.validation_errors_json, e.created_at
                FROM benchmark_evaluations e JOIN benchmark_run_cases c ON c.id=e.run_case_id
                WHERE c.benchmark_run_id=? ORDER BY c.ordinal, e.attempt_no
                """, (rs, row) -> new Evaluation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getInt(3), rs.getString(4), rs.getString(5), parse(rs.getString(6)), parse(rs.getString(7)),
                parseErrors(rs.getString(8)), rs.getTimestamp(9).toInstant()), runId);
        JudgeConfig judge = jdbc.query("""
                SELECT j.name, j.model, j.instruction, j.skills_json, j.subagents_json, j.schema_json, j.schema_hash
                FROM benchmark_judge_configs j JOIN benchmark_runs b ON b.judge_config_id=j.id WHERE b.id=?
                """, (rs, row) -> new JudgeConfig(rs.getString(1), rs.getString(2), rs.getString(3),
                judgeDefaults.additionalInstruction(rs.getString(3)), parse(rs.getString(4)),
                parse(rs.getString(5)), rs.getString(6),
                judgeDefaults.additionalSchema(rs.getString(6)), rs.getString(7)), runId)
                .stream().findFirst().orElse(null);
        return new Report(run, published.summary(), published.recommendation(),
                decisions, evaluations, judge);
    }

    public CaseDetail caseDetail(UUID runId, UUID caseId) {
        Report report = get(runId);
        var data = report.run().cases().stream().filter(item -> item.id().equals(caseId)).findFirst()
                .orElseThrow(() -> new NotFoundException("Benchmark case not found: " + caseId));
        List<Object[]> evidence = jdbc.query("SELECT manifest_json, root_path FROM benchmark_case_evidence WHERE run_case_id=?",
                (rs, row) -> new Object[]{rs.getString(1), rs.getString(2)}, caseId);
        List<String> metrics = jdbc.query("SELECT metrics_json FROM benchmark_process_metrics WHERE run_case_id=?",
                (rs, row) -> rs.getString(1), caseId);
        List<TokenUsagePair> tokenUsage = jdbc.query("""
                SELECT source.token_usage_json, candidate.token_usage_json
                FROM benchmark_run_cases c
                LEFT JOIN runs source ON source.id=c.source_run_id
                LEFT JOIN runs candidate ON candidate.id=c.candidate_run_id
                WHERE c.id=?
                """, (rs, row) -> new TokenUsagePair(parse(rs.getString(1)), parse(rs.getString(2))), caseId);
        return new CaseDetail(data, evidence.isEmpty() ? null : parse((String) evidence.getFirst()[0]),
                metrics.isEmpty() ? null : parse(metrics.getFirst()),
                tokenUsage.isEmpty() ? new TokenUsagePair(null, null) : tokenUsage.getFirst(),
                evidence.isEmpty() ? null : (String) evidence.getFirst()[1],
                report.evaluations().stream().filter(item -> item.caseId().equals(caseId)).toList());
    }

    List<Decision> decisionsForRun(UUID runId) {
        return jdbc.query("""
                SELECT d.id, d.decision, d.comment, d.decided_by, d.decided_at, r.recommended_flow
                FROM benchmark_user_decisions d JOIN benchmark_recommendations r ON r.id=d.recommendation_id
                WHERE r.benchmark_run_id=? ORDER BY d.decided_at DESC, d.id DESC LIMIT 1
                """, (rs, row) -> new Decision(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getString(6)), runId);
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
        compareCompletedRuns(null);
    }

    public void compareCompletedAsLeader(WorkerScheduleLeadership leadership) {
        compareCompletedRuns(Objects.requireNonNull(leadership));
    }

    private void compareCompletedRuns(WorkerScheduleLeadership leadership) {
        List<UUID> completed = jdbc.query("SELECT id FROM benchmark_runs WHERE status='COMPLETED'",
                (rs, row) -> rs.getObject(1, UUID.class));
        for (UUID id : completed) {
            try {
                if (leadership == null) {
                    new TransactionTemplate(transactionManager).executeWithoutResult(ignored -> compareIfChanged(id));
                } else {
                    compareIfLeader(id, leadership);
                }
            } catch (Exception ex) {
                log.error("benchmark_comparison_failed run_id={}", id, ex);
            }
        }
    }

    void compareIfLeader(UUID runId, WorkerScheduleLeadership leadership) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.executeWithoutResult(ignored -> {
            if (leadership.lockCurrentLeader()) {
                compareIfChanged(runId, leadership);
            }
        });
    }

    @Transactional
    public void compareIfChanged(UUID runId) {
        compareIfChanged(runId, null);
    }

    private void compareIfChanged(UUID runId, WorkerScheduleLeadership leadership) {
        // Serialize version allocation with other publishers and benchmark run status changes.
        List<String> statuses = jdbc.query("SELECT status FROM benchmark_runs WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getString(1), runId);
        if (statuses.isEmpty()) throw new NotFoundException("Benchmark Run not found: " + runId);
        if (!"COMPLETED".equals(statuses.getFirst())) return;

        var run = runs.get(runId);
        List<Evaluation> latest = jdbc.query("""
                SELECT e.id, e.run_case_id, e.attempt_no, e.status, e.schema_hash,
                       e.reference_result_json, e.challenger_result_json, e.validation_errors_json, e.created_at
                FROM benchmark_evaluations e JOIN benchmark_run_cases c ON c.id=e.run_case_id
                WHERE c.benchmark_run_id=? AND e.status='VALID'
                  AND e.attempt_no=(SELECT MAX(x.attempt_no) FROM benchmark_evaluations x WHERE x.run_case_id=e.run_case_id)
                ORDER BY c.ordinal
                """, (rs, row) -> new Evaluation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getInt(3), rs.getString(4), rs.getString(5), parse(rs.getString(6)), parse(rs.getString(7)),
                parseErrors(rs.getString(8)), rs.getTimestamp(9).toInstant()), runId);
        List<UUID> ids = latest.stream().map(Evaluation::id).toList();
        String idsJson = encode(ids);
        int total = run.cases().size();
        int comparable = latest.size();
        RecommendationChoice choice = recommend(latest, run.referenceFlow(), run.challengerFlow(), total);
        List<PreviousComparison> previous = jdbc.query("""
                SELECT s.evaluation_ids_json, r.id, r.recommended_flow
                FROM benchmark_comparison_snapshots s
                LEFT JOIN benchmark_recommendations r ON r.comparison_snapshot_id=s.id
                WHERE s.benchmark_run_id=? ORDER BY s.version_no DESC LIMIT 1
                """, (rs, row) -> new PreviousComparison(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3)), runId);
        if (!previous.isEmpty() && previous.getFirst().evaluationIdsJson().equals(idsJson)
                && (comparable == 0 || (previous.getFirst().recommendationId() != null
                && Objects.equals(previous.getFirst().recommendedFlow(), choice.flow())))) return;
        String schemaHash = latest.isEmpty() ? "NO_VALID_EVALUATIONS" : latest.getFirst().schemaHash();
        if (latest.stream().anyMatch(e -> !schemaHash.equals(e.schemaHash()))) {
            throw new ConflictException("Final Judge evaluations use incompatible schema hashes");
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total_cases", total);
        summary.put("comparable_cases", comparable);
        summary.put("coverage", total == 0 ? 0.0 : (double) comparable / total);
        summary.put("schema_hash", schemaHash);
        summary.put("evaluation_ids", ids);
        summary.put("reference", aggregate(latest, true));
        summary.put("challenger", aggregate(latest, false));
        summary.put("excluded_cases", run.cases().stream().filter(c -> !"EVALUATED".equals(c.status()))
                .map(c -> Map.of("case_id", c.id(), "status", c.status())).toList());
        int version = jdbc.queryForObject("SELECT COALESCE(MAX(version_no),0)+1 FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?",
                Integer.class, runId);
        UUID snapshotId = UUID.randomUUID();
        // A report may have waited for a concurrent Judge retry. Check the heartbeat again before writing.
        if (leadership != null && !leadership.isCurrentLeader()) {
            return;
        }
        jdbc.update("INSERT INTO benchmark_comparison_snapshots(id, benchmark_run_id, version_no, schema_hash, evaluation_ids_json, summary_json, created_at) VALUES(?,?,?,?,?,?,?)",
                snapshotId, runId, version, schemaHash, idsJson, encode(summary), Timestamp.from(Instant.now()));
        if (comparable > 0) {
            jdbc.update("INSERT INTO benchmark_recommendations(id, benchmark_run_id, comparison_snapshot_id, recommended_flow, reason, created_at) VALUES(?,?,?,?,?,?)",
                    UUID.randomUUID(), runId, snapshotId, choice.flow(), choice.reason(), Timestamp.from(Instant.now()));
        }
        UUID benchmarkId = run.benchmarkId();
        UUID incarnationId = leadership == null ? null : leadership.identity().incarnationId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.info("benchmark_comparison_published benchmark_id={} run_id={} snapshot_id={} version_no={} incarnation_id={}",
                        benchmarkId, runId, snapshotId, version, incarnationId);
            }
        });
    }

    private static Map<String, Object> aggregate(List<Evaluation> values, boolean reference) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<JsonNode> scores = values.stream().map(e -> reference ? e.reference() : e.challenger())
                .filter(Objects::nonNull).toList();
        if (scores.isEmpty()) {
            result.put("completeness", null); result.put("correctness", null); result.put("test_coverage", null);
            result.put("critical_vulnerabilities", null); result.put("critical_errors", null);
            if (!reference) { result.put("pass", 0); result.put("fail", 0); }
            return result;
        }
        for (String metric : List.of("completeness", "correctness", "test_coverage")) {
            result.put(metric, scores.stream().mapToInt(s -> s.path(metric).asInt()).average().orElseThrow());
        }
        for (String metric : List.of("critical_vulnerabilities", "critical_errors")) {
            result.put(metric, scores.stream().mapToInt(s -> s.path(metric).asInt()).sum());
        }
        if (!reference) {
            result.put("pass", scores.stream().filter(s -> "PASS".equals(s.path("verdict").asText())).count());
            result.put("fail", scores.stream().filter(s -> "FAIL".equals(s.path("verdict").asText())).count());
        }
        return result;
    }

    static RecommendationChoice recommend(List<Evaluation> values, String reference, String challenger, int total) {
        if (values.size() < total || values.isEmpty()) {
            return new RecommendationChoice(null, "Not all cases have valid comparable evaluations");
        }
        boolean challengerFailed = values.stream().anyMatch(value -> "FAIL".equals(value.challenger().path("verdict").asText()));
        if (challengerFailed) {
            return new RecommendationChoice(reference, "Challenger failed at least one case; keep the reference flow");
        }
        int wins = 0;
        int losses = 0;
        for (Evaluation value : values) {
            double candidate = score(value.challenger());
            double baseline = value.reference() == null ? 260 : score(value.reference());
            if (candidate > baseline) wins++;
            else if (candidate < baseline) losses++;
        }
        if (wins > losses) return new RecommendationChoice(challenger, "Challenger passed all cases and improved on the reference baseline");
        if (losses > wins) return new RecommendationChoice(reference, "Reference leads on comparable Judge metrics");
        return new RecommendationChoice(null, "Challenger passed all cases without a clear metric advantage");
    }

    private static double score(JsonNode value) {
        return value.path("completeness").asDouble() + value.path("correctness").asDouble()
                + value.path("test_coverage").asDouble()
                - 100 * (value.path("critical_vulnerabilities").asDouble() + value.path("critical_errors").asDouble());
    }

    private JsonNode parse(String value) {
        if (value == null) return null;
        try { return json.readTree(value); } catch (Exception ex) { throw new IllegalStateException("Stored benchmark JSON is invalid", ex); }
    }
    private List<String> parseErrors(String value) {
        if (value == null) return List.of();
        try { return json.readValue(value, json.getTypeFactory().constructCollectionType(List.class, String.class)); }
        catch (Exception ex) { return List.of("Stored validation errors are unavailable"); }
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
