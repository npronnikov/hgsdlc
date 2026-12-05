package ru.hgd.sdlc.application.execution.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class ArtifactMaterializer {

    private static final Logger log = LoggerFactory.getLogger(ArtifactMaterializer.class);
    private static final int MAX_GLOB_MATCHES_PER_PATTERN = 1024;

    private final ArtifactPathResolver artifactPathResolver;
    private final WorkspaceFs workspaceFs;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final AuditTxService auditTxService;
    private final ClockPort clockPort;
    private final ProducedArtifactValidationStrategySelector validationStrategySelector;

    public ArtifactMaterializer(
            ArtifactPathResolver artifactPathResolver,
            WorkspaceFs workspaceFs,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            AuditTxService auditTxService,
            ClockPort clockPort,
            ProducedArtifactValidationStrategySelector validationStrategySelector
    ) {
        this.artifactPathResolver = artifactPathResolver;
        this.workspaceFs = workspaceFs;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.auditTxService = auditTxService;
        this.clockPort = clockPort;
        this.validationStrategySelector = validationStrategySelector;
    }

    /**
     * Legacy report fallback for a non-glob command output absent both before and after execution.
     * Existing output belongs to the executor, even if unchanged during keep rework. A removed
     * baseline stays absent so required-output validation can report it without manufacturing content.
     */
    public void materializeDeclaredArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind,
            CommandResult commandResult,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy) {
        List<PathRequirement> declared = node.getProducedArtifacts() == null ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : declared) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if (runWorkspacePaths.isGlobPattern(requirement.getPath())) {
                continue;
            }
            Path path = artifactPathResolver.resolveProducedArtifactPath(run, execution, requirement.getScope(), requirement.getPath());
            String after = workspaceFs.fileChecksumOrNull(path);
            String before = beforeExplicitProduced == null ? null : beforeExplicitProduced.get(path.toString());
            boolean preserveOutput = attemptArtifactPolicy.reworkKeepChanges()
                    ? after != null || before != null
                    : after != null && !after.equals(before);
            if (preserveOutput) {
                continue;
            }
            String content = renderArtifactContent(run, node, nodeKind, commandResult, requirement.getPath());
            workspaceFs.writeFile(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    public void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, Map<String, String>> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy,
            boolean failOnMissingDeclaredOutput,
            boolean failOnMissingExpectedMutation) {
        validateNodeOutputs(run, node, execution, beforeMutations, beforeGlobProduced, beforeExplicitProduced,
                attemptArtifactPolicy, failOnMissingDeclaredOutput, failOnMissingExpectedMutation, null);
    }

    /**
     * @param producedFailures если не {@code null}, проверки produced-артефактов и expected_mutation
     *        не останавливаются на первом сбое: сюда складываются все невыполненные требования
     *        ({@code kind} = produced|mutation, {@code path}, {@code scope}, {@code expected},
     *        {@code message}); исключение бросается одно, с первым сообщением и полным списком
     *        в {@code details.failures}
     */
    public void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, Map<String, String>> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced,
            Map<String, String> beforeExplicitProduced,
            AttemptArtifactPolicy attemptArtifactPolicy,
            boolean failOnMissingDeclaredOutput,
            boolean failOnMissingExpectedMutation,
            List<Map<String, Object>> producedFailures) {
        List<PathRequirement> produced = node.getProducedArtifacts() == null ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : produced) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            boolean glob = runWorkspacePaths.isGlobPattern(requirement.getPath());
            Path explicitPath = glob ? null
                    : artifactPathResolver.resolveProducedArtifactPath(run, execution, requirement.getScope(), requirement.getPath());
            GlobResolution globResolution = glob ? resolveProducedGlob(run, execution, requirement) : null;
            Path globBase = globResolution == null ? null : globResolution.base();
            String globPattern = globResolution == null ? null : globResolution.pattern();
            ProducedArtifactValidationContext context = new ProducedArtifactValidationContext(
                    run,
                    execution,
                    requirement,
                    explicitPath,
                    globBase,
                    globPattern,
                    beforeGlobProduced.get(requirement.getPath()),
                    explicitPath == null ? null : beforeExplicitProduced.get(explicitPath.toString()),
                    failOnMissingDeclaredOutput,
                    MAX_GLOB_MATCHES_PER_PATTERN,
                    artifactPathResolver,
                    workspaceFs,
                    workspacePort,
                    (artifactRun, nodeId, artifactKey, path, scope, kind) -> recordArtifactVersion(
                            artifactRun,
                            execution,
                            nodeId,
                            artifactKey,
                            path,
                            scope,
                            kind,
                            null),
                    (auditRun, auditExecution, auditRequirement, validationType, message) -> appendValidationIgnoredAudit(
                            auditRun,
                            auditExecution,
                            auditRequirement,
                            validationType,
                            message)
            );
            ProducedArtifactValidationStrategy strategy = validationStrategySelector.select(
                    attemptArtifactPolicy,
                    requirement,
                    glob
            );
            try {
                strategy.validate(context);
            } catch (RunStepService.NodeFailureException ex) {
                if (!"NODE_VALIDATION_FAILED".equals(ex.getErrorCode())) {
                    throw ex;
                }
                if (producedFailures == null) {
                    throw ex;
                }
                Map<String, Object> failure = new HashMap<>();
                failure.put("kind", "produced");
                failure.put("path", requirement.getPath());
                failure.put("scope", requirement.getScope());
                failure.put("expected", explicitPath == null ? globPattern : explicitPath.toString());
                failure.put("message", ex.getMessage());
                producedFailures.add(failure);
            }
        }

        List<PathRequirement> mutations = node.getExpectedMutations() == null ? List.of() : node.getExpectedMutations();
        for (PathRequirement mutation : mutations) {
            if (mutation == null || mutation.getPath() == null || mutation.getPath().isBlank()) {
                continue;
            }
            boolean glob = runWorkspacePaths.isGlobPattern(mutation.getPath());
            String mutationKey = mutationKey(mutation);
            Map<String, String> beforeSnapshot = beforeMutations.getOrDefault(mutationKey, Map.of());
            Map<String, String> afterSnapshot = snapshotMutationChecksums(run, mutation);
            Set<String> changedPaths = changedPaths(beforeSnapshot, afterSnapshot);
            boolean changed = !changedPaths.isEmpty();
            if (failOnMissingExpectedMutation && Boolean.TRUE.equals(mutation.getRequired()) && !changed) {
                if (producedFailures == null) {
                    throw new RunStepService.NodeFailureException(
                            "NODE_VALIDATION_FAILED",
                            "Required expected_mutation not detected: " + mutation.getPath(),
                            true);
                }
                Map<String, Object> failure = new HashMap<>();
                failure.put("kind", "mutation");
                failure.put("path", mutation.getPath());
                failure.put("scope", mutation.getScope());
                failure.put("expected", mutation.getPath());
                failure.put("message", "Required expected_mutation not detected: " + mutation.getPath());
                producedFailures.add(failure);
            }
            if (!failOnMissingExpectedMutation && Boolean.TRUE.equals(mutation.getRequired()) && !changed) {
                appendValidationIgnoredAudit(
                        run,
                        execution,
                        mutation,
                        "expected_mutation",
                        "Required expected_mutation not detected: " + mutation.getPath());
            }
            if (glob && (mutation.getNodeId() == null || mutation.getNodeId().isBlank())) {
                appendExpectedMutationGlobAudit(run, execution, mutation, beforeSnapshot, afterSnapshot, changedPaths, "filesystem");
            }
            if (glob && mutation.getNodeId() != null && !mutation.getNodeId().isBlank()) {
                appendExpectedMutationGlobAudit(run, execution, mutation, beforeSnapshot, afterSnapshot, changedPaths, "db");
            }
            for (String changedPath : changedPaths) {
                String afterChecksum = afterSnapshot.get(changedPath);
                if (afterChecksum == null) {
                    continue;
                }
                Path path = Path.of(changedPath);
                recordArtifactVersion(
                        run,
                        execution,
                        execution.getNodeId(),
                        mutationArtifactKey(run, mutation, path, glob),
                        path,
                        artifactPathResolver.toArtifactScope(mutation.getScope()),
                        ArtifactKind.MUTATION,
                        null);
            }
        }
        if (producedFailures != null && !producedFailures.isEmpty()) {
            throw new RunStepService.NodeFailureException(
                    "NODE_VALIDATION_FAILED",
                    String.valueOf(producedFailures.get(0).get("message")),
                    true,
                    Map.of("failures", List.copyOf(producedFailures)));
        }
    }

    public Map<String, Map<String, String>> snapshotMutations(RunEntity run, List<PathRequirement> mutations) {
        Map<String, Map<String, String>> snapshot = new HashMap<>();
        if (mutations == null) {
            return snapshot;
        }
        for (PathRequirement mutation : mutations) {
            if (mutation == null || mutation.getPath() == null || mutation.getPath().isBlank()) {
                continue;
            }
            snapshot.put(mutationKey(mutation), snapshotMutationChecksums(run, mutation));
        }
        return snapshot;
    }

    public Map<String, String> snapshotExplicitProducedArtifacts(
            RunEntity run,
            NodeExecutionEntity execution,
            List<PathRequirement> produced) {
        Map<String, String> snapshot = new HashMap<>();
        if (produced == null) {
            return snapshot;
        }
        for (PathRequirement requirement : produced) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if (runWorkspacePaths.isGlobPattern(requirement.getPath())) {
                continue;
            }
            Path path = artifactPathResolver.resolveProducedArtifactPath(run, execution, requirement.getScope(), requirement.getPath());
            snapshot.put(path.toString(), workspaceFs.fileChecksumOrNull(path));
        }
        return snapshot;
    }

    public Map<String, Map<String, String>> snapshotGlobProducedArtifacts(
            RunEntity run, NodeExecutionEntity execution, List<PathRequirement> produced) {
        Map<String, Map<String, String>> perPattern = new HashMap<>();
        if (produced == null) {
            return perPattern;
        }
        for (PathRequirement req : produced) {
            if (req == null || req.getPath() == null || req.getPath().isBlank()) {
                continue;
            }
            if (!runWorkspacePaths.isGlobPattern(req.getPath())) {
                continue;
            }
            GlobResolution globResolution = resolveProducedGlob(run, execution, req);
            Path base = globResolution.base();
            String pattern = globResolution.pattern();
            Map<String, String> snapshot = new HashMap<>();
            try {
                List<Path> existing = workspacePort.glob(base, pattern);
                for (Path p : existing) {
                    String rel = base.relativize(p).toString().replace('\\', '/');
                    snapshot.put(rel, workspaceFs.fileChecksumOrNull(p));
                }
            } catch (IOException e) {
                log.warn("glob_pre_snapshot_failed pattern={} run={}: {}", req.getPath(), run.getId(), e.getMessage());
            }
            perPattern.put(req.getPath(), snapshot);
        }
        return perPattern;
    }

    private GlobResolution resolveProducedGlob(RunEntity run, NodeExecutionEntity execution, PathRequirement requirement) {
        if ("project".equals(artifactPathResolver.defaultScope(requirement.getScope()))) {
            ProjectWorkspacePathResolution resolved =
                    artifactPathResolver.resolveProjectProducedArtifactGlob(run, requirement.getPath());
            return new GlobResolution(resolved.repoRoot(), resolved.repoRelativePath());
        }
        return new GlobResolution(
                runWorkspacePaths.resolveGlobBase(run, execution, requirement.getScope()),
                requirement.getPath()
        );
    }

    private String renderArtifactContent(
            RunEntity run,
            NodeModel node,
            String nodeKind,
            CommandResult commandResult,
            String path) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(node.getTitle() == null ? node.getId() : node.getTitle()).append("\n\n");
        sb.append("- run_id: ").append(run.getId()).append("\n");
        sb.append("- flow: ").append(run.getFlowCanonicalName()).append("\n");
        sb.append("- node_id: ").append(node.getId()).append("\n");
        sb.append("- node_kind: ").append(nodeKind).append("\n");
        sb.append("- artifact_path: ").append(path).append("\n");
        sb.append("- generated_at: ").append(clockPort.now()).append("\n\n");
        sb.append("## Feature request\n\n");
        sb.append(run.getFeatureRequest()).append("\n\n");
        if (node.getInstruction() != null && !node.getInstruction().isBlank()) {
            sb.append("## Node instruction\n\n");
            sb.append(node.getInstruction()).append("\n\n");
        }
        if (commandResult != null) {
            sb.append("## Command output\n\n");
            sb.append("```text\n");
            if (commandResult.stdout() != null && !commandResult.stdout().isBlank()) {
                sb.append(commandResult.stdout()).append("\n");
            }
            if (commandResult.stderr() != null && !commandResult.stderr().isBlank()) {
                sb.append("STDERR:\n").append(commandResult.stderr()).append("\n");
            }
            sb.append("```\n");
        }
        return sb.toString();
    }

    private void recordArtifactVersion(
            RunEntity run,
            NodeExecutionEntity execution,
            String nodeId,
            String artifactKey,
            Path path,
            ArtifactScope scope,
            ArtifactKind kind,
            Integer explicitSizeBytes) {
        long size = explicitSizeBytes == null ? workspaceFs.fileSize(path) : explicitSizeBytes.longValue();
        String checksum = workspaceFs.fileChecksumOrNull(path);
        if (run.usesPerAttemptCheckpoints()) {
            auditTxService.recordArtifactVersion(
                    run.getId(), execution.getId(), nodeId, artifactKey, path.toString(), scope, kind, checksum, size);
        } else {
            auditTxService.recordArtifactVersion(
                    run.getId(), nodeId, artifactKey, path.toString(), scope, kind, checksum, size);
        }
    }

    private void appendValidationIgnoredAudit(
            RunEntity run,
            NodeExecutionEntity execution,
            PathRequirement requirement,
            String validationType,
            String message) {
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                AuditEvent.NODE_VALIDATION_IGNORED,
                ActorType.SYSTEM,
                "runtime",
                Map.of(
                        "validation_type", validationType,
                        "path", requirement.getPath(),
                        "scope", requirement.getScope(),
                        "required", Boolean.TRUE.equals(requirement.getRequired()),
                        "message", message
                )
        );
    }

    private Map<String, String> snapshotMutationChecksums(RunEntity run, PathRequirement mutation) {
        Map<String, String> snapshot = new LinkedHashMap<>();
        List<Path> candidates = artifactPathResolver.resolveExpectedMutationCandidatePaths(run, mutation);
        for (Path candidate : candidates) {
            snapshot.put(candidate.toString(), workspaceFs.fileChecksumOrNull(candidate));
        }
        return snapshot;
    }

    private Set<String> changedPaths(Map<String, String> beforeSnapshot, Map<String, String> afterSnapshot) {
        Set<String> paths = new LinkedHashSet<>();
        paths.addAll(beforeSnapshot.keySet());
        paths.addAll(afterSnapshot.keySet());
        return paths.stream()
                .filter((path) -> {
                    String beforeChecksum = beforeSnapshot.get(path);
                    String afterChecksum = afterSnapshot.get(path);
                    return beforeChecksum == null ? afterChecksum != null : !beforeChecksum.equals(afterChecksum);
                })
                .sorted(Comparator.naturalOrder())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private String mutationKey(PathRequirement mutation) {
        String nodeId = mutation.getNodeId() == null ? "" : mutation.getNodeId().trim();
        return mutation.getScope() + "::" + mutation.getPath() + "::" + nodeId;
    }

    private String mutationArtifactKey(RunEntity run, PathRequirement mutation, Path path, boolean glob) {
        if (!glob) {
            return artifactPathResolver.artifactKeyForPath(mutation.getPath());
        }
        String relativePath = runWorkspacePaths.resolveProjectRoot(run).relativize(path).toString().replace('\\', '/');
        return artifactPathResolver.artifactKeyForGlobMatch(relativePath);
    }

    private void appendExpectedMutationGlobAudit(
            RunEntity run,
            NodeExecutionEntity execution,
            PathRequirement requirement,
            Map<String, String> beforeSnapshot,
            Map<String, String> afterSnapshot,
            Set<String> changedPaths,
            String resolutionMode
    ) {
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                AuditEvent.NODE_VALIDATION_IGNORED,
                ActorType.SYSTEM,
                "runtime",
                Map.of(
                        "validation_type", "expected_mutation_glob_scan",
                        "pattern", requirement.getPath(),
                        "node_id", requirement.getNodeId() == null ? "" : requirement.getNodeId(),
                        "resolution_mode", resolutionMode,
                        "matched_count_before", beforeSnapshot.size(),
                        "matched_count_after", afterSnapshot.size(),
                        "changed_count", changedPaths.size()
                )
        );
    }

    private record GlobResolution(Path base, String pattern) {
    }
}
