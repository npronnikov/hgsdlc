package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactMaterializer;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicyResolver;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.StepSummaryService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class NodeExecutionSupportService {
    private static final Logger log = LoggerFactory.getLogger(NodeExecutionSupportService.class);
    private static final int APPROX_BYTES_PER_TOKEN = 4;

    private final ArtifactMaterializer artifactMaterializer;
    private final WorkspacePort workspacePort;
    private final ArtifactPathResolver artifactPathResolver;
    private final WorkspaceFs workspaceFs;
    private final StepSummaryService stepSummaryService;
    private final AttemptArtifactPolicyResolver attemptArtifactPolicyResolver;
    private final RunArtifactCarryForwardService runArtifactCarryForwardService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final long maxInlineArtifactBytes;
    private final ObjectMapper objectMapper;

    public NodeExecutionSupportService(
            ArtifactMaterializer artifactMaterializer,
            WorkspacePort workspacePort,
            ArtifactPathResolver artifactPathResolver,
            WorkspaceFs workspaceFs,
            StepSummaryService stepSummaryService,
            AttemptArtifactPolicyResolver attemptArtifactPolicyResolver,
            RunArtifactCarryForwardService runArtifactCarryForwardService,
            RunWorkspacePaths runWorkspacePaths,
            ObjectMapper objectMapper,
            @Value("${runtime.max-inline-artifact-tokens:16384}") Integer maxInlineArtifactTokens
    ) {
        this.artifactMaterializer = artifactMaterializer;
        this.workspacePort = workspacePort;
        this.artifactPathResolver = artifactPathResolver;
        this.workspaceFs = workspaceFs;
        this.stepSummaryService = stepSummaryService;
        this.attemptArtifactPolicyResolver = attemptArtifactPolicyResolver;
        this.runArtifactCarryForwardService = runArtifactCarryForwardService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.objectMapper = objectMapper;
        int inlineTokens = normalizeMaxInlineArtifactTokens(maxInlineArtifactTokens);
        this.maxInlineArtifactBytes = (long) inlineTokens * APPROX_BYTES_PER_TOKEN;
    }

    public void materializeDeclaredArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind,
            CommandResult commandResult,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy
    ) {
        artifactMaterializer.materializeDeclaredArtifacts(
                run, node, execution, nodeKind, commandResult, beforeExplicitProduced, attemptArtifactPolicy);
    }

    public void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, Map<String, String>> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy
    ) {
        FlowModel flowModel = parseFlowSnapshot(run);
        artifactMaterializer.validateNodeOutputs(
                run,
                node,
                execution,
                beforeMutations,
                beforeGlobProduced,
                beforeExplicitProduced,
                attemptArtifactPolicy,
                shouldFailOnMissingDeclaredOutput(flowModel),
                shouldFailOnMissingExpectedMutation(flowModel));
    }

    /**
     * @param producedFailures сюда собираются все невыполненные produced-требования
     *        ({@code path}, {@code scope}, {@code expected}, {@code message}); проверка не
     *        останавливается на первом сбое
     */
    public void validateNodeOutputsCollectingFailures(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, Map<String, String>> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy,
            List<Map<String, Object>> producedFailures
    ) {
        FlowModel flowModel = parseFlowSnapshot(run);
        artifactMaterializer.validateNodeOutputs(
                run,
                node,
                execution,
                beforeMutations,
                beforeGlobProduced,
                beforeExplicitProduced,
                attemptArtifactPolicy,
                shouldFailOnMissingDeclaredOutput(flowModel),
                shouldFailOnMissingExpectedMutation(flowModel),
                producedFailures);
    }

    public Map<String, Map<String, String>> snapshotMutations(RunEntity run, List<PathRequirement> mutations) {
        return artifactMaterializer.snapshotMutations(run, mutations);
    }

    public Map<String, Map<String, String>> snapshotGlobProducedArtifacts(
            RunEntity run,
            NodeExecutionEntity execution,
            List<PathRequirement> produced
    ) {
        return artifactMaterializer.snapshotGlobProducedArtifacts(run, execution, produced);
    }

    public Map<String, String> snapshotExplicitProducedArtifacts(
            RunEntity run,
            NodeExecutionEntity execution,
            List<PathRequirement> produced
    ) {
        return artifactMaterializer.snapshotExplicitProducedArtifacts(run, execution, produced);
    }

    public AttemptArtifactPolicy resolveAttemptArtifactPolicy(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return attemptArtifactPolicyResolver.resolve(run, node, execution);
    }

    public void carryForwardRunScopedProducedArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            AttemptArtifactPolicy attemptArtifactPolicy
    ) {
        runArtifactCarryForwardService.carryForwardRunScopedProducedArtifacts(run, node, execution, attemptArtifactPolicy);
    }

    public List<Map<String, Object>> resolveExecutionContext(RunEntity run, NodeModel node) {
        List<Map<String, Object>> resolved = new ArrayList<>();
        List<InlineArtifactContext> inlineCandidates = new ArrayList<>();
        List<ExecutionContextEntry> entries = node.getExecutionContext() == null ? List.of()
                : node.getExecutionContext();
        for (ExecutionContextEntry entry : entries) {
            if (entry == null || entry.getType() == null || entry.getType().isBlank()) {
                continue;
            }
            String type = TextUtil.normalize(entry.getType());
            boolean required = Boolean.TRUE.equals(entry.getRequired());
            switch (type) {
                case "user_request" -> resolved.add(Map.of("type", "user_request", "value", run.getFeatureRequest()));
                case "file_ref" -> {
                    Path path = "project".equals(TextUtil.normalize(entry.getScope()))
                            ? artifactPathResolver.resolveProjectArtifactPath(run, entry.getPath()).absolutePath()
                            : runWorkspacePaths.resolvePath(run, entry.getScope(), entry.getPath());
                    if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                        if (required) {
                            throw new NodeFailureException("MISSING_EXECUTION_CONTEXT",
                                    "Missing required file_ref: path=" + entry.getPath(), false);
                        }
                        continue;
                    }
                    resolved.add(Map.of("type", type, "path", path.toString(), "transfer_mode", "by_ref"));
                }
                case "artifact_ref" -> {
                    Path path = artifactPathResolver.resolveArtifactRefPath(run, entry.getNodeId(), entry.getScope(), entry.getPath());
                    if (path == null || !workspacePort.exists(path)) {
                        if (required) {
                            throw new NodeFailureException(
                                    "MISSING_EXECUTION_CONTEXT",
                                    "Missing required artifact_ref: node_id=" + entry.getNodeId() + ", path="
                                            + entry.getPath(),
                                    false);
                        }
                        continue;
                    }
                    String transferMode = normalizeTransferMode(entry.getTransferMode());
                    if ("by_value".equals(transferMode)) {
                        long sizeBytes = workspaceFs.fileSize(path);
                        inlineCandidates.add(new InlineArtifactContext(
                                artifactPathResolver.artifactKeyForPath(entry.getPath()),
                                path,
                                entry.getNodeId() == null ? "" : entry.getNodeId(),
                                sizeBytes));
                    } else {
                        resolved.add(byRefArtifactContext(path, artifactPathResolver.artifactKeyForPath(entry.getPath()),
                                entry.getNodeId() == null ? "" : entry.getNodeId()));
                    }
                }
                default -> {
                }
            }
        }

        long totalInlineBytes = inlineCandidates.stream().mapToLong(InlineArtifactContext::sizeBytes).sum();
        boolean inlineOverflow = totalInlineBytes > maxInlineArtifactBytes;
        if (inlineOverflow) {
            log.warn(
                    "artifact_ref by_value total exceeds limit: requested={} bytes (~{} tokens), limit={} bytes. Fallback to by_ref for {} artifact(s)",
                    totalInlineBytes,
                    approxTokens(totalInlineBytes),
                    maxInlineArtifactBytes,
                    inlineCandidates.size());
        }
        for (InlineArtifactContext candidate : inlineCandidates) {
            if (inlineOverflow) {
                resolved.add(byRefArtifactContext(candidate.path(), candidate.artifactKey(), candidate.sourceNodeId()));
                continue;
            }
            String content = readInlineArtifactContent(candidate.path());
            resolved.add(Map.of(
                    "type", "artifact_ref",
                    "artifact_key", candidate.artifactKey(),
                    "path", candidate.path().toString(),
                    "source_node_id", candidate.sourceNodeId(),
                    "transfer_mode", "by_value",
                    "content", content,
                    "content_checksum", ChecksumUtil.sha256(content),
                    "size_bytes", candidate.sizeBytes(),
                    "size_tokens_approx", approxTokens(candidate.sizeBytes())));
        }
        return resolved;
    }

    private Map<String, Object> byRefArtifactContext(Path path, String artifactKey, String sourceNodeId) {
        return Map.of(
                "type", "artifact_ref",
                "artifact_key", artifactKey,
                "path", path.toString(),
                "source_node_id", sourceNodeId,
                "transfer_mode", "by_ref");
    }

    private String readInlineArtifactContent(Path path) {
        try {
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("Failed to read inline artifact content: path={}", path, ex);
            return "";
        }
    }

    public String extractStepSummary(RunEntity run, NodeExecutionEntity execution, String stdout) {
        return stepSummaryService.extractStepSummary(run, execution, stdout);
    }

    public String extractStepSummaryFromStdout(String stdout) {
        return stepSummaryService.extractStepSummaryFromStdout(stdout);
    }

    public Path resolveStepSummaryPath(RunEntity run, NodeExecutionEntity execution) {
        return stepSummaryService.resolveStepSummaryPath(run, execution);
    }

    public void validateStepSummaryOrThrow(String stepSummaryJson, String nodeKind, String nodeId, int attemptNo) {
        stepSummaryService.validateStepSummaryOrThrow(stepSummaryJson, nodeKind, nodeId, attemptNo);
    }

    public String extractStepSummaryRoute(String stepSummaryJson) {
        return stepSummaryService.extractStepSummaryRoute(stepSummaryJson);
    }

    public String extractStringFromJson(String json, String field) {
        return stepSummaryService.extractStringFromJson(json, field);
    }

    public Path resolveProjectRoot(RunEntity run) {
        return runWorkspacePaths.resolveProjectRoot(run);
    }

    public Path resolveNodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        return runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
    }

    private boolean shouldFailOnMissingDeclaredOutput(FlowModel flowModel) {
        return !Boolean.FALSE.equals(flowModel.getFailOnMissingDeclaredOutput());
    }

    private boolean shouldFailOnMissingExpectedMutation(FlowModel flowModel) {
        return !Boolean.FALSE.equals(flowModel.getFailOnMissingExpectedMutation());
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    public List<HumanInputEditableArtifact> resolveHumanInputEditableArtifacts(
            HumanInputArtifactResolver resolver,
            RunEntity run,
            NodeModel humanInputNode,
            NodeExecutionEntity execution
    ) {
        return resolver.resolve(run, humanInputNode, execution);
    }

    public boolean isProducedArtifactDeclared(
            NodeModel sourceNode,
            String artifactPath,
            String scope
    ) {
        return artifactPathResolver.isProducedArtifactDeclared(sourceNode, artifactPath, scope);
    }

    public Path resolvePath(RunEntity run, String scopeRaw, String value) {
        return runWorkspacePaths.resolvePath(run, scopeRaw, value);
    }

    public boolean isGlobPattern(String path) {
        return runWorkspacePaths.isGlobPattern(path);
    }

    public Path resolveGlobBase(RunEntity run, NodeExecutionEntity execution, String scopeRaw) {
        return runWorkspacePaths.resolveGlobBase(run, execution, scopeRaw);
    }

    public Path resolveProducedArtifactPath(RunEntity run, NodeExecutionEntity execution, String scopeRaw,
                                            String fileName) {
        return artifactPathResolver.resolveProducedArtifactPath(run, execution, scopeRaw, fileName);
    }

    public Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        return artifactPathResolver.resolveArtifactRefPath(run, sourceNodeId, scopeRaw, fileName);
    }

    public Path resolveArtifactRefGlobMatch(Path base, String pattern) {
        return artifactPathResolver.resolveArtifactRefGlobMatch(base, pattern);
    }

    public String fileChecksumOrNull(Path path) {
        return workspaceFs.fileChecksumOrNull(path);
    }

    public long fileSize(Path path) {
        return workspaceFs.fileSize(path);
    }

    public ArtifactScope toArtifactScope(String scopeRaw) {
        return artifactPathResolver.toArtifactScope(scopeRaw);
    }

    public String defaultScope(String scopeRaw) {
        return artifactPathResolver.defaultScope(scopeRaw);
    }

    public String artifactKeyForPath(String path) {
        return artifactPathResolver.artifactKeyForPath(path);
    }

    public String artifactKeyForGlobMatch(String relativePath) {
        return artifactPathResolver.artifactKeyForGlobMatch(relativePath);
    }

    private String normalizeTransferMode(String value) {
        String normalized = TextUtil.normalize(TextUtil.trimToNull(value));
        if ("by_value".equals(normalized)) {
            return "by_value";
        }
        return "by_ref";
    }

    private int normalizeMaxInlineArtifactTokens(Integer configuredValue) {
        if (configuredValue == null || configuredValue <= 0) {
            return 16_384;
        }
        return configuredValue;
    }

    private long approxTokens(long bytes) {
        if (bytes <= 0) {
            return 0;
        }
        return Math.max(1, Math.round((double) bytes / APPROX_BYTES_PER_TOKEN));
    }

    private record InlineArtifactContext(
            String artifactKey,
            Path path,
            String sourceNodeId,
            long sizeBytes) {
    }
}
