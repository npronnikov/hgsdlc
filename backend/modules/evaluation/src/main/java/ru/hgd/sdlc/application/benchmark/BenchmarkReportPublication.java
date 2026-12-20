package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public class BenchmarkReportPublication extends BenchmarkReportQueries {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkReportPublication.class);
    private static final int PUBLICATION_PAGE_SIZE = 100;
    private static final String PENDING_REPORTS = """
            SELECT id FROM benchmark_runs WHERE status='COMPLETED'
              AND (report_checked_resource_version IS NULL OR report_checked_resource_version <> resource_version)
            """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BenchmarkRunQueries runs;

    public BenchmarkReportPublication(JdbcTemplate jdbc, ObjectMapper json, BenchmarkRunQueries runs,
            BenchmarkJudgeDefaults judgeDefaults) {
        super(jdbc, json, runs, judgeDefaults);
        this.jdbc = jdbc;
        this.json = json;
        this.runs = runs;
    }

    record RecommendationChoice(String flow, String reason) {}
    private record PreviousComparison(String evaluationIdsJson, UUID recommendationId, String recommendedFlow) {}
    private record ReportRevision(String status, long resourceVersion, Long checkedVersion) {}

    @FunctionalInterface
    public interface PublicationFence {
        boolean commit(BooleanSupplier operation);
    }

    public record PublicationSummary(long processed, long created, long skipped, long failed) {}

    private static final class ReportFailure extends RuntimeException {
        private ReportFailure(RuntimeException cause) {
            super(cause);
        }
    }

    public PublicationSummary publishFenced(PublicationFence fence) {
        long processed = 0;
        long created = 0;
        long skipped = 0;
        long failed = 0;
        UUID afterId = null;
        while (true) {
            List<UUID> pending = afterId == null
                    ? jdbc.query(PENDING_REPORTS + " ORDER BY id LIMIT ?", (rs, row) -> rs.getObject(1, UUID.class),
                            PUBLICATION_PAGE_SIZE)
                    : jdbc.query(PENDING_REPORTS + " AND id>? ORDER BY id LIMIT ?", (rs, row) -> rs.getObject(1, UUID.class),
                            afterId, PUBLICATION_PAGE_SIZE);
            for (UUID id : pending) {
                processed++;
                try {
                    if (fence.commit(() -> {
                        try {
                            return checkReport(id, true);
                        } catch (RuntimeException problem) {
                            throw new ReportFailure(problem);
                        }
                    })) {
                        created++;
                    } else {
                        skipped++;
                    }
                } catch (ReportFailure problem) {
                    failed++;
                    log.error("benchmark_comparison_failed run_id={}", id, problem.getCause());
                }
                afterId = id;
            }
            if (pending.size() < PUBLICATION_PAGE_SIZE) break;
        }
        return new PublicationSummary(processed, created, skipped, failed);
    }

    @Transactional
    public void compareIfChanged(UUID runId) {
        checkReport(runId, false);
    }

    private boolean checkReport(UUID runId, boolean pendingOnly) {
        // Serialize version allocation with other publishers and benchmark run status changes.
        List<ReportRevision> revisions = jdbc.query("""
                SELECT status, resource_version, report_checked_resource_version
                FROM benchmark_runs WHERE id=? FOR UPDATE
                """, (rs, row) -> new ReportRevision(rs.getString(1), rs.getLong(2), rs.getObject(3, Long.class)), runId);
        if (revisions.isEmpty()) {
            if (pendingOnly) return false;
            throw new NotFoundException("Benchmark Run not found: " + runId);
        }
        ReportRevision revision = revisions.getFirst();
        if (!"COMPLETED".equals(revision.status())) return false;
        if (pendingOnly && Objects.equals(revision.checkedVersion(), revision.resourceVersion())) return false;

        boolean created = compareCurrentReport(runId);
        int updated = jdbc.update("""
                UPDATE benchmark_runs SET report_checked_resource_version=?
                WHERE id=? AND status='COMPLETED' AND resource_version=?
                """, revision.resourceVersion(), runId, revision.resourceVersion());
        if (updated != 1) {
            throw new IllegalStateException("Benchmark Run revision changed during report publication: " + runId);
        }
        return created;
    }

    private boolean compareCurrentReport(UUID runId) {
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
                && Objects.equals(previous.getFirst().recommendedFlow(), choice.flow())))) return false;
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
        jdbc.update("INSERT INTO benchmark_comparison_snapshots(id, benchmark_run_id, version_no, schema_hash, evaluation_ids_json, summary_json, created_at) VALUES(?,?,?,?,?,?,?)",
                snapshotId, runId, version, schemaHash, idsJson, encode(summary), Timestamp.from(Instant.now()));
        if (comparable > 0) {
            jdbc.update("INSERT INTO benchmark_recommendations(id, benchmark_run_id, comparison_snapshot_id, recommended_flow, reason, created_at) VALUES(?,?,?,?,?,?)",
                    UUID.randomUUID(), runId, snapshotId, choice.flow(), choice.reason(), Timestamp.from(Instant.now()));
        }
        UUID benchmarkId = run.benchmarkId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.info("benchmark_comparison_published benchmark_id={} run_id={} snapshot_id={} version_no={}",
                        benchmarkId, runId, snapshotId, version);
            }
        });
        return true;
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

    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
