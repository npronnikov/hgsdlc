package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class BenchmarkRunService extends BenchmarkRunQueries {
    private final JdbcTemplate jdbc;
    private final BenchmarkBasketService baskets;
    private final ExecutionRunRepository sourceRuns;
    private final WorkflowRepository flows;
    private final FlowYamlParser flowParser;
    private final MultirepoFlowPathService paths;
    private final ObjectMapper json;
    private final BenchmarkJudgeDefaults judgeDefaults;
    private final BenchmarkJudgeCatalog judgeCatalog;
    private final RunModelResolutionService modelResolution;
    private final AiInstructionEnvVarScanner envVarScanner;
    private final ExternalGateBindingService externalGateBindingService;
    private final ProjectTransactionQueries projects;

    private BenchmarkCaseOwnership ownership;

    @Autowired
    private CatalogExecutionSnapshots catalogSnapshots;

    public BenchmarkRunService(JdbcTemplate jdbc, BenchmarkBasketService baskets, ExecutionRunRepository sourceRuns,
            WorkflowRepository flows, FlowYamlParser flowParser, MultirepoFlowPathService paths, ObjectMapper json,
            BenchmarkJudgeDefaults judgeDefaults, BenchmarkJudgeCatalog judgeCatalog,
            RunModelResolutionService modelResolution, AiInstructionEnvVarScanner envVarScanner,
            ExternalGateBindingService externalGateBindingService, ProjectTransactionQueries projects) {
        super(jdbc, json);
        this.jdbc = jdbc;
        this.baskets = baskets;
        this.sourceRuns = sourceRuns;
        this.flows = flows;
        this.flowParser = flowParser;
        this.paths = paths;
        this.json = json;
        this.judgeDefaults = judgeDefaults;
        this.judgeCatalog = judgeCatalog;
        this.modelResolution = modelResolution;
        this.envVarScanner = envVarScanner;
        this.externalGateBindingService = externalGateBindingService;
        this.projects = projects;
    }

    @Autowired(required = false)
    void setCaseOwnership(BenchmarkCaseOwnership ownership) {
        this.ownership = ownership;
    }

    public record DraftRequest(UUID basketId, String challengerFlow, String gateMode,
                               String judgeName, String judgeModel, String language, String additionalInstruction,
                               List<String> skills, List<String> subagents, String additionalSchemaJson,
                               Map<String, String> env, Map<String, String> externalGateBindings, String runModel) {
        public DraftRequest {
            runModel = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(runModel);
        }
    }

    public void validateDraft(DraftRequest request) {
        if (request == null || request.basketId() == null) throw new ValidationException("basket_id is required");
        var basket = baskets.get(request.basketId());
        if (basket.cases().isEmpty()) throw new ValidationException("Basket needs at least one source Run");
        requirePublished(basket.referenceFlow());
        FlowVersion challenger = requireFlow(request.challengerFlow());
        Set<String> requiredAliases = paths.extractProjectPathAliases(flowParser.parse(challenger.getFlowYaml()));
        if (!basket.aliases().containsAll(requiredAliases)) {
            throw new ValidationException("Challenger Flow requires aliases missing from the basket: " + requiredAliases);
        }
        String gateMode = request.gateMode() == null ? "AUTOMATIC" : request.gateMode().toUpperCase();
        if (!Set.of("AUTOMATIC", "MANUAL").contains(gateMode)) throw new ValidationException("Invalid gate mode");
        if (request.judgeModel() == null || request.judgeModel().isBlank()) {
            throw new ValidationException("Final Judge model is required");
        }
        requireJudgeCatalog(challenger, request);
        validatedRunModel(challenger, request.runModel());
        validatedEnv(challenger, request.env());
        validatedGateBindings(basket.projectId(), challenger, request.externalGateBindings());
        judgeDefaults.instruction(request.language(), request.additionalInstruction());
        judgeDefaults.schema(request.additionalSchemaJson());
    }

    record PreparedCases(UUID basketId, long basketVersion, Map<UUID, PreparedCase> cases) {}

    private record PreparedCase(UUID sourceId, long sourceVersion, Identity owner, String manifest, Instant checkedAt) {}

    boolean usesOwnedCases() {
        return ownership != null;
    }

    PreparedCases prepareOwnedCases(UUID basketId, long expectedBasketVersion, DraftRequest request,
            String callerCredential) {
        var basket = baskets.get(basketId);
        if (basket.resourceVersion() != expectedBasketVersion || basket.cases().isEmpty()) {
            throw new ConflictException("Benchmark basket changed or is empty");
        }
        Map<UUID, PreparedCase> prepared = new LinkedHashMap<>();
        for (var item : basket.cases()) {
            Identity owner = ownership.sourceOwner(item.sourceRunId());
            var run = sourceRuns.findById(item.sourceRunId())
                    .orElseThrow(() -> new ConflictException("Source Run was explicitly purged: " + item.sourceRunId()));
            String manifest = sourceManifest(item.id());
            var health = baskets.checkSource(run, basket.aliases(), owner, callerCredential);
            requireUnchangedManifest(item, manifest, health);
            prepared.put(item.id(), new PreparedCase(run.getId(), run.getResourceVersion(), owner, manifest,
                    health.checkedAt()));
        }
        validateDraft(request);
        return new PreparedCases(basket.id(), basket.resourceVersion(), Map.copyOf(prepared));
    }

    void lockPreparedOwners(PreparedCases prepared) {
        ownership.lockOwners(prepared.cases().values().stream().map(PreparedCase::owner)
                .collect(Collectors.toSet()));
    }

    void requireActiveLaunchProject(UUID projectId) {
        requireActiveProject(projects.findById(projectId), projectId);
    }

    void lockActiveLaunchProject(UUID projectId) {
        requireActiveProject(projects.lockById(projectId), projectId);
    }

    private static void requireActiveProject(Optional<Project> found, UUID projectId) {
        var project = found.orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ProjectArchivedException(projectId);
        }
    }

    @Transactional
    public RunView launch(UUID benchmarkId, long benchmarkVersion, DraftRequest request, String actor) {
        lockActiveLaunchProject(launchBasket(request).projectId());
        return launchWithLockedProject(benchmarkId, benchmarkVersion, request, actor, null);
    }

    /** The caller holds the project lock and has locked any prepared source owners in the same transaction. */
    RunView launchWithLockedProject(UUID benchmarkId, long benchmarkVersion, DraftRequest request, String actor,
            PreparedCases prepared) {
        if (ownership != null && prepared == null) {
            throw new RunWorkerUnavailableException("Benchmark launch requires source workspace verification");
        }
        UUID id = createDraft(benchmarkId, benchmarkVersion, request, actor, prepared != null);
        return start(id, 0, prepared);
    }

    private UUID createDraft(UUID benchmarkId, long benchmarkVersion, DraftRequest request, String actor,
            boolean catalogChecked) {
        var basket = launchBasket(request);
        if (basket.cases().isEmpty()) throw new ValidationException("Basket needs at least one source Run");
        FlowVersion reference = requirePublished(basket.referenceFlow());
        FlowVersion challenger = requireFlow(request.challengerFlow());
        Set<String> requiredAliases = paths.extractProjectPathAliases(flowParser.parse(challenger.getFlowYaml()));
        if (!basket.aliases().containsAll(requiredAliases)) {
            throw new ValidationException("Challenger Flow requires aliases missing from the basket: " + requiredAliases);
        }
        String gateMode = request.gateMode() == null ? "AUTOMATIC" : request.gateMode().toUpperCase();
        if (!Set.of("AUTOMATIC", "MANUAL").contains(gateMode)) throw new ValidationException("Invalid gate mode");
        if (request.judgeModel() == null || request.judgeModel().isBlank()) {
            throw new ValidationException("Final Judge model is required");
        }
        if (!catalogChecked) {
            requireJudgeCatalog(challenger, request);
            validatedRunModel(challenger, request.runModel());
        }
        Map<String, String> env = validatedEnv(challenger, request.env());
        Map<String, String> externalGateBindings = validatedGateBindings(basket.projectId(), challenger,
                request.externalGateBindings());
        String instruction = judgeDefaults.instruction(request.language(), request.additionalInstruction());
        String schema = judgeDefaults.schema(request.additionalSchemaJson());
        UUID id = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        Instant now = Instant.now();
        String comparisonMode = reference.getFlowId().equals(challenger.getFlowId()) ? "SELF_FLOW" : "OTHER_FLOW";
        String config = config(basket, reference, challenger, env, externalGateBindings, request.runModel());
        jdbc.update("INSERT INTO benchmark_runs(id, benchmark_id, benchmark_version, project_id, basket_id, reference_flow, challenger_flow, comparison_mode, gate_mode, status, config_json, judge_config_id, created_by, created_at, resource_version) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)",
                id, benchmarkId, benchmarkVersion, basket.projectId(), basket.id(), basket.referenceFlow(), request.challengerFlow(),
                comparisonMode, gateMode, "DRAFT", config, null, actor, Timestamp.from(now));
        jdbc.update("INSERT INTO benchmark_judge_configs(id, benchmark_run_id, name, model, instruction, skills_json, subagents_json, schema_json, schema_hash, created_at, resource_version) VALUES(?,?,?,?,?,?,?,?,?,?,0)",
                configId, id, request.judgeName() == null || request.judgeName().isBlank() ? "Final Judge" : request.judgeName(),
                request.judgeModel(), instruction, encode(safeList(request.skills())),
                encode(safeList(request.subagents())), schema, hash(schema), Timestamp.from(now));
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", configId, id);
        return id;
    }

    private BenchmarkBasketService.Basket launchBasket(DraftRequest request) {
        if (request == null || request.basketId() == null) throw new ValidationException("basket_id is required");
        return baskets.get(request.basketId());
    }

    private RunView start(UUID id, long expectedVersion, PreparedCases prepared) {
        RunView run = get(id);
        if (!"DRAFT".equals(run.status()) || run.resourceVersion() != expectedVersion) {
            throw new ConflictException("Benchmark draft changed before start");
        }
        FlowVersion challenger = requireFlow(run.challengerFlow());
        validatedEnv(challenger, run.env());
        if (prepared == null) {
            validatedRunModel(challenger, run.runModel());
        }
        validatedGateBindings(run.projectId(), challenger, run.externalGateBindings());
        if (run.basketId() == null) throw new ConflictException("Benchmark basket is unavailable");
        baskets.lockBasket(run.basketId());
        var basket = baskets.get(run.basketId());
        if (!basket.projectId().equals(run.projectId()) || basket.cases().isEmpty()) {
            throw new ConflictException("Benchmark basket changed or is empty");
        }
        if (prepared != null && (!prepared.basketId().equals(basket.id())
                || prepared.basketVersion() != basket.resourceVersion()
                || prepared.cases().size() != basket.cases().size())) {
            throw new ConflictException("Benchmark basket changed before launch");
        }
        if (prepared != null) {
            lockPreparedSources(basket, prepared);
        }
        List<Map<String, Object>> frozen = new ArrayList<>();
        int ordinal = 0;
        for (var basketCase : basket.cases()) {
            if (prepared == null) {
                lockSourceRun(basketCase.sourceRunId());
            }
            String manifest = sourceManifest(basketCase.id());
            Instant checkedAt;
            String workerId = null;
            if (prepared == null) {
                var health = baskets.health(basketCase.sourceRunId(), basket.aliases());
                requireUnchangedManifest(basketCase, manifest, health);
                checkedAt = health.checkedAt();
            } else {
                var checked = prepared.cases().get(basketCase.id());
                if (!checked.manifest().equals(manifest)) {
                    throw new ConflictException("Benchmark source manifest changed before launch");
                }
                checkedAt = checked.checkedAt();
                workerId = checked.owner().workerId();
            }
            ordinal++;
            insertCase(run, ordinal, basketCase, manifest, checkedAt, workerId);
            Map<String, Object> caseFingerprint = new LinkedHashMap<>();
            caseFingerprint.put("source_run_uuid", basketCase.sourceRunId());
            caseFingerprint.put("manifest_sha256", hash(manifest));
            frozen.add(caseFingerprint);
        }
        Map<String, Object> judge = jdbc.queryForMap("""
                SELECT schema_hash, model, instruction, skills_json, subagents_json FROM benchmark_judge_configs
                WHERE id=(SELECT judge_config_id FROM benchmark_runs WHERE id=?)
                """, id);
        String catalogSnapshot = catalogSnapshots == null ? null : catalogSnapshots.captureBenchmark(challenger,
                List.of(readRefs((String) judge.get("skills_json"))), List.of(readRefs((String) judge.get("subagents_json"))));
        if (catalogSnapshot != null) {
            jdbc.update("UPDATE benchmark_runs SET catalog_snapshot_json=? WHERE id=?", catalogSnapshot, id);
        }
        Map<String, Object> frozenConfig = new LinkedHashMap<>();
        if (catalogSnapshot != null) frozenConfig.put("catalog_snapshot_sha256", hash(catalogSnapshot));
        frozenConfig.put("reference_flow", run.referenceFlow());
        frozenConfig.put("challenger_flow", run.challengerFlow());
        if (run.runModel() != null) frozenConfig.put("run_model", run.runModel());
        frozenConfig.put("comparison_mode", run.comparisonMode());
        frozenConfig.put("gate_mode", run.gateMode());
        frozenConfig.put("env", new java.util.TreeMap<>(run.env()));
        frozenConfig.put("external_gate_bindings", new java.util.TreeMap<>(run.externalGateBindings()));
        frozenConfig.put("judge_schema_hash", judge.get("schema_hash"));
        frozenConfig.put("judge_model", judge.get("model"));
        frozenConfig.put("judge_instruction_sha256", hash((String) judge.get("instruction")));
        frozenConfig.put("judge_skills_sha256", hash((String) judge.get("skills_json")));
        frozenConfig.put("judge_subagents_sha256", hash((String) judge.get("subagents_json")));
        frozenConfig.put("cases", frozen);
        String configHash = hash(encode(frozenConfig));
        int updated = jdbc.update("UPDATE benchmark_runs SET status='RUNNING', config_hash=?, started_at=?, resource_version=resource_version+1 WHERE id=? AND status='DRAFT' AND resource_version=?",
                configHash, Timestamp.from(Instant.now()), id, expectedVersion);
        if (updated != 1) throw new ConflictException("Benchmark draft changed before start");
        return get(id);
    }

    private String[] readRefs(String raw) {
        try {
            return json.readValue(raw, String[].class);
        } catch (JsonProcessingException e) {
            throw new ValidationException("Stored benchmark Judge references are invalid");
        }
    }

    private void lockPreparedSources(BenchmarkBasketService.Basket basket, PreparedCases prepared) {
        var ordered = basket.cases().stream()
                .sorted(Comparator.comparing(BenchmarkBasketService.BasketCase::sourceRunId)).toList();
        for (var item : ordered) {
            var checked = prepared.cases().get(item.id());
            if (checked == null || !checked.sourceId().equals(item.sourceRunId())
                    || lockSourceRun(item.sourceRunId()).getResourceVersion() != checked.sourceVersion()) {
                throw new ConflictException("Benchmark source changed before launch: " + item.sourceRunId());
            }
        }
    }

    private RunEntity lockSourceRun(UUID sourceId) {
        return sourceRuns.findByIdForUpdate(sourceId)
                .orElseThrow(() -> new ConflictException("Source Run was explicitly purged: " + sourceId));
    }

    private String sourceManifest(UUID basketCaseId) {
        return jdbc.queryForObject("SELECT source_manifest_json FROM benchmark_basket_cases WHERE id=?",
                String.class, basketCaseId);
    }

    private void requireUnchangedManifest(BenchmarkBasketService.BasketCase item, String original,
            BenchmarkSourceHealth health) {
        String changeReason = baskets.manifestChangeReason(original, health);
        if (changeReason != null) {
            throw new ConflictException("Source Run health changed: " + item.sourceRunId() + ": " + changeReason);
        }
    }

    private void insertCase(RunView benchmark, int ordinal, BenchmarkBasketService.BasketCase basketCase,
            String manifest, Instant checkedAt, String workerId) {
        UUID id = UUID.randomUUID();
        if (workerId == null) {
            jdbc.update("""
                    INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_id, source_run_uuid,
                        source_manifest_json, feature_request, status, availability_status, health_checked_at,
                        resource_version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 'HEALTHY', ?, 0)
                    """, id, benchmark.id(), ordinal, basketCase.sourceRunId(), basketCase.sourceRunId(),
                    manifest, basketCase.featureRequest(), Timestamp.from(checkedAt));
            return;
        }

        int inserted = jdbc.update("""
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_id, source_run_uuid,
                    source_manifest_json, feature_request, status, availability_status, health_checked_at,
                    resource_version, worker_id)
                SELECT ?, ?, ?, r.id, r.id, ?, ?, 'PENDING', 'HEALTHY', ?, 0, r.worker_id
                FROM runs r
                WHERE r.id=? AND r.worker_id=? AND r.project_id=? AND r.flow_canonical_name=?
                    AND r.status='COMPLETED' AND r.cleared_at IS NULL
                """, id, benchmark.id(), ordinal, manifest, basketCase.featureRequest(), Timestamp.from(checkedAt),
                basketCase.sourceRunId(), workerId, benchmark.projectId(), benchmark.referenceFlow());
        if (inserted != 1) {
            throw new RunWorkerUnavailableException("Benchmark source ownership changed before case creation");
        }
    }

    private FlowVersion requirePublished(String canonicalName) {
        FlowVersion flow = requireFlow(canonicalName);
        if (flow.getStatus() != FlowStatus.PUBLISHED) throw new ValidationException("Flow is not published: " + canonicalName);
        return flow;
    }

    private FlowVersion requireFlow(String canonicalName) {
        if (canonicalName == null || canonicalName.isBlank()) throw new ValidationException("Flow is required");
        return flows.findFirstByCanonicalName(canonicalName)
                .orElseThrow(() -> new NotFoundException("Flow not found: " + canonicalName));
    }

    private void requireJudgeCatalog(FlowVersion challenger, DraftRequest request) {
        if (modelResolution.loadModels(challenger.getCodingAgent()).stream()
                .noneMatch(model -> model.modelId().equals(request.judgeModel()))) {
            throw new ValidationException("Final Judge model is unavailable for " + challenger.getCodingAgent());
        }
        judgeCatalog.validate(challenger.getCodingAgent(), safeList(request.skills()), safeList(request.subagents()));
    }

    private void validatedRunModel(FlowVersion challenger, String requestedModel) {
        // Missing on definitions saved before candidate model selection: retain runtime defaults.
        if (requestedModel != null && modelResolution.loadModels(challenger.getCodingAgent()).stream()
                .noneMatch(model -> model.modelId().equals(requestedModel))) {
            throw new ValidationException("Candidate Run model is unavailable for " + challenger.getCodingAgent());
        }
    }

    Map<String, String> validatedEnv(FlowVersion challenger, Map<String, String> requested) {
        Map<String, String> env = new LinkedHashMap<>();
        if (requested != null) requested.forEach((key, value) -> {
            if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
                env.put(key.trim(), value.trim());
            }
        });
        Set<String> missing = new TreeSet<>(envVarScanner.collectRequiredEnvVars(flowParser.parse(challenger.getFlowYaml())));
        missing.removeAll(env.keySet());
        if (!missing.isEmpty()) throw new ValidationException("Missing env variables: " + String.join(", ", missing));
        return env;
    }

    private Map<String, String> validatedGateBindings(UUID projectId, FlowVersion challenger,
                                                       Map<String, String> requested) {
        Map<String, String> bindings = new LinkedHashMap<>();
        if (requested != null) requested.forEach((key, value) -> {
            if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
                bindings.put(key.trim(), value.trim());
            }
        });
        externalGateBindingService.validateBindingPossible(projectId, flowParser.parse(challenger.getFlowYaml()), bindings);
        return bindings;
    }

    private String config(BenchmarkBasketService.Basket basket, FlowVersion reference,
                          FlowVersion challenger, Map<String, String> env, Map<String, String> externalGateBindings,
                          String runModel) {
        Map<String, Object> config = new LinkedHashMap<>(Map.of("basket_id", basket.id(),
                "repository_aliases", basket.aliases(), "reference_flow_id", reference.getFlowId(),
                "challenger_flow_id", challenger.getFlowId(), "env", env,
                "external_gate_bindings", externalGateBindings));
        if (runModel != null) config.put("run_model", runModel);
        return encode(config);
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
