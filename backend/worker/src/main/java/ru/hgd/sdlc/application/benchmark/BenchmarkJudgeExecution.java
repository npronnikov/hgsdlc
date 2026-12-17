package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Runs and validates the Final Judge with the caller's ownership guard around workspace and ACP operations. */
@RequiredArgsConstructor
public class BenchmarkJudgeExecution {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkJudgeExecution.class);
    private enum SchemaShape { COMPARATIVE, LEGACY_DUAL, CANDIDATE_ONLY }

    private final ObjectMapper json;
    private final AcpRuntimePort acp;
    private final BenchmarkJudgeResources resources;

    @Autowired
    private CatalogExecutionSnapshots catalogSnapshots;

    record Configuration(UUID id, String model, String instruction, String skillsJson, String subagentsJson,
                         String schema, String schemaHash, UUID benchmarkRunId, String catalogSnapshotJson) {
        Configuration(UUID id, String model, String instruction, String skillsJson, String subagentsJson,
                      String schema, String schemaHash) {
            this(id, model, instruction, skillsJson, subagentsJson, schema, schemaHash, null, null);
        }
    }

    record Result(String raw, String reference, String candidate, String error) {
        boolean valid() { return error == null; }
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
            CatalogExecutionSnapshots.Snapshot snapshot = config.catalogSnapshotJson() != null
                    ? json.readValue(config.catalogSnapshotJson(), CatalogExecutionSnapshots.Snapshot.class)
                    : catalogSnapshots != null && config.benchmarkRunId() != null
                    ? catalogSnapshots.ensureBenchmarkSnapshot(config.benchmarkRunId()) : null;
            if (snapshot == null) resources.materialize(judgeRoot, codingAgent, skillRefs, subagentRefs);
            else resources.materialize(judgeRoot, codingAgent, skillRefs, subagentRefs, snapshot);
            BenchmarkJudgeSchema.requireValidSchema(config.schema());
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

    Result failure(UUID contextId, String raw, Exception ex) {
        log.error("benchmark_final_judge_failed context_id={}", contextId, ex);
        return new Result(raw, null, null, ex.getMessage() == null ? "Final Judge failed" : ex.getMessage());
    }

    List<String> validate(String customSchema, JsonNode result) {
        List<String> errors = new ArrayList<>(BenchmarkJudgeSchema.validateResult(customSchema, result));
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

    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static final class InvalidResult extends RuntimeException {
        private InvalidResult(String message) { super(message); }
    }
}
