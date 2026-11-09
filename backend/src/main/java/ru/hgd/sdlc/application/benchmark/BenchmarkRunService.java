package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkRunService {
    public static final String CORE_SCHEMA = """
            {"type":"object","additionalProperties":true,"required":["reference","challenger"],
            "properties":{"reference":{"$ref":"#/$defs/result"},"challenger":{"$ref":"#/$defs/result"}},
            "$defs":{"result":{"type":"object","additionalProperties":true,
            "required":["completeness","correctness","test_coverage","critical_vulnerabilities","critical_errors","verdict","summary","findings"],
            "properties":{"completeness":{"type":"integer","minimum":0,"maximum":100},
            "correctness":{"type":"integer","minimum":0,"maximum":100},
            "test_coverage":{"type":"integer","minimum":0,"maximum":100},
            "critical_vulnerabilities":{"type":"integer","minimum":0},
            "critical_errors":{"type":"integer","minimum":0},
            "verdict":{"enum":["PASS","FAIL"]},"summary":{"type":"string"},
            "findings":{"type":"array","items":{"type":"string"}}}}}}
            """;

    private final JdbcTemplate jdbc;
    private final BenchmarkBasketService baskets;
    private final ExecutionRunRepository sourceRuns;
    private final WorkflowRepository flows;
    private final FlowYamlParser flowParser;
    private final MultirepoFlowPathService paths;
    private final ObjectMapper json;

    public record DraftRequest(UUID basketId, String challengerFlow, String gateMode,
                               String judgeName, String judgeModel, String judgeInstruction,
                               List<String> skills, List<String> subagents, String schemaJson) {}
    public record RunView(UUID id, UUID projectId, UUID basketId, String referenceFlow,
                          String challengerFlow, String comparisonMode, String gateMode,
                          String status, String configHash, Instant createdAt, Instant startedAt,
                          Instant finishedAt, long resourceVersion, List<CaseView> cases) {}
    public record CaseView(UUID id, int ordinal, UUID sourceRunUuid, UUID candidateRunUuid,
                           boolean sourceRunAvailable, boolean candidateRunAvailable,
                           String featureRequest, String status, String candidateStatus,
                           String judgeStatus, String availabilityStatus, String healthReason,
                           Instant healthCheckedAt, String errorCode, String errorMessage) {}

    @Transactional
    public UUID createDraft(DraftRequest request, String actor) {
        if (request == null || request.basketId() == null) throw new ValidationException("basket_id is required");
        var basket = baskets.get(request.basketId());
        if (basket.cases().isEmpty()) throw new ValidationException("Basket needs at least one source Run");
        FlowVersion reference = requirePublished(basket.referenceFlow());
        FlowVersion challenger = requirePublished(request.challengerFlow());
        Set<String> requiredAliases = paths.extractProjectPathAliases(flowParser.parse(challenger.getFlowYaml()));
        if (!basket.aliases().containsAll(requiredAliases)) {
            throw new ValidationException("Challenger Flow requires aliases missing from the basket: " + requiredAliases);
        }
        String gateMode = request.gateMode() == null ? "AUTOMATIC" : request.gateMode().toUpperCase();
        if (!Set.of("AUTOMATIC", "MANUAL").contains(gateMode)) throw new ValidationException("Invalid gate mode");
        if (request.judgeModel() == null || request.judgeModel().isBlank()
                || request.judgeInstruction() == null || request.judgeInstruction().isBlank()) {
            throw new ValidationException("Final Judge model and instruction are required");
        }
        String schema = request.schemaJson() == null || request.schemaJson().isBlank() ? CORE_SCHEMA : request.schemaJson();
        requireCoreSchema(schema);
        UUID id = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        Instant now = Instant.now();
        String comparisonMode = reference.getFlowId().equals(challenger.getFlowId()) ? "SELF_FLOW" : "OTHER_FLOW";
        String config = encode(Map.of("basket_id", basket.id(), "repository_aliases", basket.aliases(),
                "reference_flow_id", reference.getFlowId(), "challenger_flow_id", challenger.getFlowId()));
        jdbc.update("INSERT INTO benchmark_runs(id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode, gate_mode, status, config_json, judge_config_id, created_by, created_at, resource_version) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0)",
                id, basket.projectId(), basket.id(), basket.referenceFlow(), request.challengerFlow(),
                comparisonMode, gateMode, "DRAFT", config, null, actor, Timestamp.from(now));
        jdbc.update("INSERT INTO benchmark_judge_configs(id, benchmark_run_id, name, model, instruction, skills_json, subagents_json, schema_json, schema_hash, created_at, resource_version) VALUES(?,?,?,?,?,?,?,?,?,?,0)",
                configId, id, request.judgeName() == null || request.judgeName().isBlank() ? "Final Judge" : request.judgeName(),
                request.judgeModel(), request.judgeInstruction(), encode(safeList(request.skills())),
                encode(safeList(request.subagents())), schema, hash(schema), Timestamp.from(now));
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", configId, id);
        return id;
    }

    @Transactional
    public RunView updateDraft(UUID id, DraftRequest request, long expectedVersion) {
        RunView run = get(id);
        if (!"DRAFT".equals(run.status()) || run.resourceVersion() != expectedVersion) {
            throw new ConflictException("Benchmark draft changed before update");
        }
        if (request == null || request.basketId() == null) throw new ValidationException("basket_id is required");
        var basket = baskets.get(request.basketId());
        if (!run.projectId().equals(basket.projectId()) || basket.cases().isEmpty()) {
            throw new ValidationException("Basket must belong to this project and contain source Runs");
        }
        FlowVersion reference = requirePublished(basket.referenceFlow());
        FlowVersion challenger = requirePublished(request.challengerFlow());
        Set<String> requiredAliases = paths.extractProjectPathAliases(flowParser.parse(challenger.getFlowYaml()));
        if (!basket.aliases().containsAll(requiredAliases)) {
            throw new ValidationException("Challenger Flow requires aliases missing from the basket: " + requiredAliases);
        }
        String gateMode = request.gateMode() == null ? "AUTOMATIC" : request.gateMode().toUpperCase();
        if (!Set.of("AUTOMATIC", "MANUAL").contains(gateMode)) throw new ValidationException("Invalid gate mode");
        if (request.judgeModel() == null || request.judgeModel().isBlank()
                || request.judgeInstruction() == null || request.judgeInstruction().isBlank()) {
            throw new ValidationException("Final Judge model and instruction are required");
        }
        String schema = request.schemaJson() == null || request.schemaJson().isBlank() ? CORE_SCHEMA : request.schemaJson();
        requireCoreSchema(schema);
        String mode = reference.getFlowId().equals(challenger.getFlowId()) ? "SELF_FLOW" : "OTHER_FLOW";
        String config = encode(Map.of("basket_id", basket.id(), "repository_aliases", basket.aliases(),
                "reference_flow_id", reference.getFlowId(), "challenger_flow_id", challenger.getFlowId()));
        int updated = jdbc.update("""
                UPDATE benchmark_runs SET basket_id=?, reference_flow=?, challenger_flow=?, comparison_mode=?,
                    gate_mode=?, config_json=?, resource_version=resource_version+1
                WHERE id=? AND status='DRAFT' AND resource_version=?
                """, basket.id(), basket.referenceFlow(), request.challengerFlow(), mode,
                gateMode, config, id, expectedVersion);
        if (updated != 1) throw new ConflictException("Benchmark draft changed before update");
        jdbc.update("""
                UPDATE benchmark_judge_configs SET name=?, model=?, instruction=?, skills_json=?, subagents_json=?,
                    schema_json=?, schema_hash=?, resource_version=resource_version+1
                WHERE id=(SELECT judge_config_id FROM benchmark_runs WHERE id=?)
                """, request.judgeName() == null || request.judgeName().isBlank() ? "Final Judge" : request.judgeName(),
                request.judgeModel(), request.judgeInstruction(), encode(safeList(request.skills())),
                encode(safeList(request.subagents())), schema, hash(schema), id);
        return get(id);
    }

    @Transactional
    public RunView start(UUID id, long expectedVersion) {
        RunView run = get(id);
        if (!"DRAFT".equals(run.status()) || run.resourceVersion() != expectedVersion) {
            throw new ConflictException("Benchmark draft changed before start");
        }
        if (run.basketId() == null) throw new ConflictException("Benchmark basket is unavailable");
        baskets.lockBasket(run.basketId());
        var basket = baskets.get(run.basketId());
        if (!basket.projectId().equals(run.projectId()) || basket.cases().isEmpty()) {
            throw new ConflictException("Benchmark basket changed or is empty");
        }
        List<Map<String, Object>> frozen = new ArrayList<>();
        int ordinal = 0;
        for (var basketCase : basket.cases()) {
            sourceRuns.findByIdForUpdate(basketCase.sourceRunId())
                    .orElseThrow(() -> new ConflictException("Source Run was explicitly purged: " + basketCase.sourceRunId()));
            String original = jdbc.queryForObject("SELECT source_manifest_json FROM benchmark_basket_cases WHERE id=?",
                    String.class, basketCase.id());
            var health = baskets.health(basketCase.sourceRunId(), basket.aliases());
            if (!"HEALTHY".equals(health.status()) || !original.equals(encode(health.manifest()))) {
                throw new ConflictException("Source Run health changed: " + basketCase.sourceRunId() + ": " + health.reason());
            }
            ordinal++;
            UUID caseId = UUID.randomUUID();
            jdbc.update("INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_id, source_run_uuid, source_manifest_json, feature_request, status, availability_status, health_checked_at, resource_version) VALUES(?,?,?,?,?,?,?,?,?,?,0)",
                    caseId, id, ordinal, basketCase.sourceRunId(), basketCase.sourceRunId(), original,
                    basketCase.featureRequest(), "PENDING", "HEALTHY", Timestamp.from(health.checkedAt()));
            frozen.add(Map.of("case_id", caseId, "source_run_uuid", basketCase.sourceRunId(),
                    "manifest_sha256", hash(original)));
        }
        Map<String, Object> judge = jdbc.queryForMap("""
                SELECT schema_hash, model, instruction FROM benchmark_judge_configs
                WHERE id=(SELECT judge_config_id FROM benchmark_runs WHERE id=?)
                """, id);
        String configHash = hash(encode(Map.of(
                "reference_flow", run.referenceFlow(), "challenger_flow", run.challengerFlow(),
                "comparison_mode", run.comparisonMode(), "gate_mode", run.gateMode(),
                "judge_schema_hash", judge.get("schema_hash"), "judge_model", judge.get("model"),
                "judge_instruction_sha256", hash((String) judge.get("instruction")), "cases", frozen)));
        int updated = jdbc.update("UPDATE benchmark_runs SET status='RUNNING', config_hash=?, started_at=?, resource_version=resource_version+1 WHERE id=? AND status='DRAFT' AND resource_version=?",
                configHash, Timestamp.from(Instant.now()), id, expectedVersion);
        if (updated != 1) throw new ConflictException("Benchmark draft changed before start");
        return get(id);
    }

    public RunView get(UUID id) {
        List<RunView> rows = jdbc.query("SELECT id, project_id, basket_id, reference_flow, challenger_flow, comparison_mode, gate_mode, status, config_hash, created_at, started_at, finished_at, resource_version FROM benchmark_runs WHERE id=?",
                (rs, row) -> new RunView(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getObject("basket_id", UUID.class), rs.getString("reference_flow"),
                        rs.getString("challenger_flow"), rs.getString("comparison_mode"), rs.getString("gate_mode"),
                        rs.getString("status"), rs.getString("config_hash"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("started_at") == null ? null : rs.getTimestamp("started_at").toInstant(),
                        rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
                        rs.getLong("resource_version"), List.of()), id);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark Run not found: " + id);
        RunView run = rows.getFirst();
        return new RunView(run.id(), run.projectId(), run.basketId(), run.referenceFlow(), run.challengerFlow(),
                run.comparisonMode(), run.gateMode(), run.status(), run.configHash(), run.createdAt(),
                run.startedAt(), run.finishedAt(), run.resourceVersion(), cases(id));
    }

    public List<RunView> list(UUID projectId) {
        List<UUID> ids = jdbc.query("SELECT id FROM benchmark_runs WHERE project_id=? ORDER BY created_at DESC",
                (rs, row) -> rs.getObject(1, UUID.class), projectId);
        return ids.stream().map(this::get).toList();
    }

    public List<CaseView> cases(UUID runId) {
        return jdbc.query("SELECT id, ordinal, source_run_uuid, candidate_run_uuid, source_run_id, candidate_run_id, feature_request, status, candidate_status, judge_status, availability_status, health_reason, health_checked_at, error_code, error_message FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal",
                (rs, row) -> new CaseView(rs.getObject("id", UUID.class), rs.getInt("ordinal"),
                        rs.getObject("source_run_uuid", UUID.class), rs.getObject("candidate_run_uuid", UUID.class),
                        rs.getObject("source_run_id") != null, rs.getObject("candidate_run_id") != null,
                        rs.getString("feature_request"), rs.getString("status"), rs.getString("candidate_status"),
                        rs.getString("judge_status"), rs.getString("availability_status"),
                        rs.getString("health_reason"),
                        rs.getTimestamp("health_checked_at") == null ? null : rs.getTimestamp("health_checked_at").toInstant(),
                        rs.getString("error_code"), rs.getString("error_message")), runId);
    }

    private FlowVersion requirePublished(String canonicalName) {
        if (canonicalName == null || canonicalName.isBlank()) throw new ValidationException("Flow is required");
        FlowVersion flow = flows.findFirstByCanonicalName(canonicalName)
                .orElseThrow(() -> new NotFoundException("Flow not found: " + canonicalName));
        if (flow.getStatus() != FlowStatus.PUBLISHED) throw new ValidationException("Flow is not published: " + canonicalName);
        return flow;
    }

    private void requireCoreSchema(String schema) {
        try {
            var root = json.readTree(schema);
            var required = root.path("$defs").path("result").path("required");
            if (!required.isArray()) throw new ValidationException("Final Judge schema must retain core result fields");
            for (String field : List.of("completeness", "correctness", "test_coverage", "critical_vulnerabilities",
                    "critical_errors", "verdict", "summary", "findings")) {
                boolean found = false;
                for (var item : required) if (field.equals(item.asText())) found = true;
                if (!found) throw new ValidationException("Final Judge schema lacks required core field: " + field);
            }
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid Final Judge JSON Schema");
        }
    }

    private static List<String> safeList(List<String> value) { return value == null ? List.of() : List.copyOf(value); }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
