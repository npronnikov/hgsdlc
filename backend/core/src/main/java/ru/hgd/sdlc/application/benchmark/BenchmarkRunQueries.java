package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RequiredArgsConstructor
public class BenchmarkRunQueries {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public record RunView(UUID id, UUID projectId, UUID basketId, String referenceFlow,
                          String challengerFlow, String comparisonMode, String gateMode,
                          String status, String configHash, Instant createdAt, Instant startedAt,
                          Instant finishedAt, long resourceVersion, Map<String, String> env,
                          List<String> envKeys, List<String> repositoryAliases,
                          Map<String, String> externalGateBindings, List<CaseView> cases,
                          UUID benchmarkId, long benchmarkVersion, String runModel) {}
    public record CaseView(UUID id, int ordinal, UUID sourceRunUuid, UUID candidateRunUuid,
                           boolean sourceRunAvailable, boolean candidateRunAvailable,
                           String featureRequest, String status, String candidateStatus, String candidateNodeId,
                           String judgeStatus, String availabilityStatus, String healthReason,
                           Instant healthCheckedAt, String errorCode, String errorMessage) {}

    public RunView get(UUID id) {
        List<RunView> rows = jdbc.query("SELECT id, benchmark_id, benchmark_version, project_id, basket_id, reference_flow, challenger_flow, comparison_mode, gate_mode, status, config_hash, config_json, created_at, started_at, finished_at, resource_version FROM benchmark_runs WHERE id=?",
                (rs, row) -> {
                    String config = rs.getString("config_json");
                    Map<String, String> storedEnv = readStringMap(config, "env");
                    return new RunView(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                            rs.getObject("basket_id", UUID.class), rs.getString("reference_flow"),
                            rs.getString("challenger_flow"), rs.getString("comparison_mode"), rs.getString("gate_mode"),
                            rs.getString("status"), rs.getString("config_hash"), rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("started_at") == null ? null : rs.getTimestamp("started_at").toInstant(),
                            rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
                            rs.getLong("resource_version"), "DRAFT".equals(rs.getString("status")) ? storedEnv : Map.of(),
                            List.copyOf(storedEnv.keySet()), readStringList(config, "repository_aliases"),
                            readStringMap(config, "external_gate_bindings"), List.of(),
                            rs.getObject("benchmark_id", UUID.class), rs.getLong("benchmark_version"), readRunModel(config));
                }, id);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark Run not found: " + id);
        RunView run = rows.getFirst();
        return new RunView(run.id(), run.projectId(), run.basketId(), run.referenceFlow(), run.challengerFlow(),
                run.comparisonMode(), run.gateMode(), run.status(), run.configHash(), run.createdAt(),
                run.startedAt(), run.finishedAt(), run.resourceVersion(), run.env(),
                run.envKeys(), run.repositoryAliases(),
                run.externalGateBindings(), cases(id), run.benchmarkId(), run.benchmarkVersion(), run.runModel());
    }

    public List<RunView> list(UUID projectId) {
        List<UUID> ids = jdbc.query("SELECT id FROM benchmark_runs WHERE project_id=? ORDER BY created_at DESC",
                (rs, row) -> rs.getObject(1, UUID.class), projectId);
        return ids.stream().map(this::get).toList();
    }

    public List<RunView> listForBenchmark(UUID benchmarkId) {
        List<UUID> ids = jdbc.query("SELECT id FROM benchmark_runs WHERE benchmark_id=? ORDER BY created_at DESC, id DESC",
                (rs, row) -> rs.getObject(1, UUID.class), benchmarkId);
        return ids.stream().map(this::get).toList();
    }

    public List<CaseView> cases(UUID runId) {
        return jdbc.query("""
                SELECT c.id, c.ordinal, c.source_run_uuid, c.candidate_run_uuid, c.source_run_id,
                       c.candidate_run_id, c.feature_request, c.status,
                       COALESCE(r.status, c.candidate_status) AS candidate_status,
                       r.current_node_id AS candidate_node_id, c.judge_status,
                       c.availability_status, c.health_reason, c.health_checked_at,
                       COALESCE(c.error_code, r.error_code) AS error_code,
                       COALESCE(c.error_message, r.error_message) AS error_message
                FROM benchmark_run_cases c LEFT JOIN runs r ON r.id=c.candidate_run_id
                WHERE c.benchmark_run_id=? ORDER BY c.ordinal
                """,
                (rs, row) -> new CaseView(rs.getObject("id", UUID.class), rs.getInt("ordinal"),
                        rs.getObject("source_run_uuid", UUID.class), rs.getObject("candidate_run_uuid", UUID.class),
                        rs.getObject("source_run_id") != null, rs.getObject("candidate_run_id") != null,
                        rs.getString("feature_request"), rs.getString("status"), rs.getString("candidate_status"),
                        rs.getString("candidate_node_id"),
                        rs.getString("judge_status"), rs.getString("availability_status"),
                        rs.getString("health_reason"),
                        rs.getTimestamp("health_checked_at") == null ? null : rs.getTimestamp("health_checked_at").toInstant(),
                        rs.getString("error_code"), rs.getString("error_message")), runId);
    }

    private String readRunModel(String config) {
        try { return json.readTree(config).path("run_model").asText(null); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid benchmark configuration", ex); }
    }

    private Map<String, String> readStringMap(String config, String field) {
        try {
            var node = json.readTree(config).path(field);
            if (!node.isObject()) return Map.of();
            Map<String, String> env = new LinkedHashMap<>();
            node.fields().forEachRemaining(entry -> env.put(entry.getKey(), entry.getValue().asText()));
            return env;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid benchmark configuration", ex);
        }
    }

    private List<String> readStringList(String config, String field) {
        try {
            var node = json.readTree(config).path(field);
            if (!node.isArray()) return List.of();
            List<String> values = new ArrayList<>();
            node.forEach(item -> values.add(item.asText()));
            return values;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid benchmark configuration", ex);
        }
    }
}
