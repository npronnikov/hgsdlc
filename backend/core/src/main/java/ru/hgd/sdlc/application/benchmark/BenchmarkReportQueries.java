package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
public class BenchmarkReportQueries {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BenchmarkRunQueries runs;
    private final BenchmarkJudgeDefaults judgeDefaults;

    public record Evaluation(UUID id, UUID caseId, int attempt, String status, String schemaHash,
                             JsonNode reference, JsonNode challenger, List<String> errors, Instant createdAt) {}
    public record Recommendation(UUID id, UUID snapshotId, String flow, String reason, Instant createdAt) {}
    public record Decision(UUID id, String decision, String comment, String actor, Instant at, String recommendedFlow) {}
    public record JudgeConfig(String name, String model, String instruction, String additionalInstruction,
                              JsonNode skills, JsonNode subagents, String schemaJson,
                              String additionalSchemaJson, String schemaHash) {}
    public record TokenUsagePair(JsonNode reference, JsonNode challenger) {}
    public record CaseDetail(BenchmarkRunQueries.CaseView data, JsonNode evidenceManifest,
                             JsonNode processMetrics, TokenUsagePair tokenUsage,
                             String evidenceRoot, List<Evaluation> evaluations) {}
    public record Report(BenchmarkRunQueries.RunView run, JsonNode summary, Recommendation recommendation,
                         List<Decision> decisions, List<Evaluation> evaluations, JudgeConfig judge) {}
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

    JsonNode parse(String value) {
        if (value == null) return null;
        try { return json.readTree(value); } catch (Exception ex) { throw new IllegalStateException("Stored benchmark JSON is invalid", ex); }
    }
    List<String> parseErrors(String value) {
        if (value == null) return List.of();
        try { return json.readValue(value, json.getTypeFactory().constructCollectionType(List.class, String.class)); }
        catch (Exception ex) { return List.of("Stored validation errors are unavailable"); }
    }
}
