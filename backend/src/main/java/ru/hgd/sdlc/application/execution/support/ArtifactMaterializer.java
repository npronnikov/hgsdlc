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
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    public ArtifactMaterializer(
            ArtifactPathResolver artifactPathResolver,
            WorkspaceFs workspaceFs,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            AuditTxService auditTxService,
            ClockPort clockPort
    ) {
        this.artifactPathResolver = artifactPathResolver;
        this.workspaceFs = workspaceFs;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.auditTxService = auditTxService;
        this.clockPort = clockPort;
    }

    public void materializeDeclaredArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind,
            CommandResult commandResult) {
        List<PathRequirement> declared = node.getProducedArtifacts() == null ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : declared) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if (runWorkspacePaths.isGlobPattern(requirement.getPath())) {
                continue;
            }
            Path path = artifactPathResolver.resolveProducedArtifactPath(run, execution, requirement.getScope(), requirement.getPath());
            String content = renderArtifactContent(run, node, nodeKind, commandResult, requirement.getPath());
            workspaceFs.writeFile(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    public void validateNodeOutputs(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            Map<String, String> beforeMutations,
            Map<String, Map<String, String>> beforeGlobProduced,
            boolean failOnMissingDeclaredOutput,
            boolean failOnMissingExpectedMutation) {
        List<PathRequirement> produced = node.getProducedArtifacts() == null ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : produced) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if (runWorkspacePaths.isGlobPattern(requirement.getPath())) {
                validateGlobArtifact(
                        run,
                        execution,
                        requirement,
                        beforeGlobProduced.get(requirement.getPath()),
                        failOnMissingDeclaredOutput);
            } else {
                Path path = artifactPathResolver.resolveProducedArtifactPath(run, execution, requirement.getScope(), requirement.getPath());
                boolean exists = workspacePort.exists(path);
                if (failOnMissingDeclaredOutput && Boolean.TRUE.equals(requirement.getRequired()) && !exists) {
                    throw new RunStepService.NodeFailureException(
                            "NODE_VALIDATION_FAILED",
                            "Required produced artifact missing: " + requirement.getPath(),
                            true);
                }
                if (exists) {
                    recordArtifactVersion(
                            run,
                            execution.getNodeId(),
                            artifactPathResolver.artifactKeyForPath(requirement.getPath()),
                            path,
                            artifactPathResolver.toArtifactScope(requirement.getScope()),
                            ArtifactKind.PRODUCED,
                            null);
                }
            }
        }

        List<PathRequirement> mutations = node.getExpectedMutations() == null ? List.of() : node.getExpectedMutations();
        for (PathRequirement mutation : mutations) {
            if (mutation == null || mutation.getPath() == null || mutation.getPath().isBlank()) {
                continue;
            }
            Path path = runWorkspacePaths.resolvePath(run, mutation.getScope(), mutation.getPath());
            String beforeChecksum = beforeMutations.get(path.toString());
            String afterChecksum = workspaceFs.fileChecksumOrNull(path);
            boolean changed = beforeChecksum == null ? afterChecksum != null : !beforeChecksum.equals(afterChecksum);
            if (failOnMissingExpectedMutation && Boolean.TRUE.equals(mutation.getRequired()) && !changed) {
                throw new RunStepService.NodeFailureException(
                        "NODE_VALIDATION_FAILED",
                        "Required expected_mutation not detected: " + mutation.getPath(),
                        true);
            }
            if (changed && workspacePort.exists(path)) {
                recordArtifactVersion(
                        run,
                        execution.getNodeId(),
                        artifactPathResolver.artifactKeyForPath(mutation.getPath()),
                        path,
                        artifactPathResolver.toArtifactScope(mutation.getScope()),
                        ArtifactKind.MUTATION,
                        null);
            }
        }
    }

    public Map<String, String> snapshotMutations(RunEntity run, List<PathRequirement> mutations) {
        Map<String, String> snapshot = new HashMap<>();
        if (mutations == null) {
            return snapshot;
        }
        for (PathRequirement mutation : mutations) {
            if (mutation == null || mutation.getPath() == null || mutation.getPath().isBlank()) {
                continue;
            }
            Path path = runWorkspacePaths.resolvePath(run, mutation.getScope(), mutation.getPath());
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
            Path base = runWorkspacePaths.resolveGlobBase(run, execution, req.getScope());
            Map<String, String> snapshot = new HashMap<>();
            try {
                List<Path> existing = workspacePort.glob(base, req.getPath());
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

    private void validateGlobArtifact(
            RunEntity run,
            NodeExecutionEntity execution,
            PathRequirement requirement,
            Map<String, String> snapshot,
            boolean failOnMissingDeclaredOutput) {
        Path base = runWorkspacePaths.resolveGlobBase(run, execution, requirement.getScope());
        List<Path> matches;
        try {
            matches = workspacePort.glob(base, requirement.getPath());
        } catch (IOException e) {
            throw new RunStepService.NodeFailureException("NODE_VALIDATION_FAILED",
                    "Glob evaluation failed for: " + requirement.getPath(), true);
        }
        if (matches.size() > MAX_GLOB_MATCHES_PER_PATTERN) {
            throw new RunStepService.NodeFailureException("GLOB_RESULT_TOO_LARGE",
                    "Glob pattern matched more than " + MAX_GLOB_MATCHES_PER_PATTERN
                            + " files: " + requirement.getPath(), true);
        }
        List<GlobMatch> newOrChanged = new ArrayList<>();
        for (Path match : matches) {
            String rel = base.relativize(match).toString().replace('\\', '/');
            String afterChecksum = workspaceFs.fileChecksumOrNull(match);
            String beforeChecksum = snapshot == null ? null : snapshot.get(rel);
            boolean isNew = beforeChecksum == null && afterChecksum != null;
            boolean isChanged = beforeChecksum != null && afterChecksum != null
                    && !beforeChecksum.equals(afterChecksum);
            if (isNew || isChanged) {
                newOrChanged.add(new GlobMatch(match, rel));
            }
        }
        if (failOnMissingDeclaredOutput && Boolean.TRUE.equals(requirement.getRequired()) && newOrChanged.isEmpty()) {
            throw new RunStepService.NodeFailureException("NODE_VALIDATION_FAILED",
                    "Required produced artifact has no new or changed matches (glob): "
                            + requirement.getPath(), true);
        }
        for (GlobMatch m : newOrChanged) {
            recordArtifactVersion(
                    run, execution.getNodeId(),
                    artifactPathResolver.artifactKeyForGlobMatch(m.relPath()), m.path(),
                    artifactPathResolver.toArtifactScope(requirement.getScope()),
                    ArtifactKind.PRODUCED, null);
        }
    }

    private void recordArtifactVersion(
            RunEntity run,
            String nodeId,
            String artifactKey,
            Path path,
            ArtifactScope scope,
            ArtifactKind kind,
            Integer explicitSizeBytes) {
        long size = explicitSizeBytes == null ? workspaceFs.fileSize(path) : explicitSizeBytes.longValue();
        auditTxService.recordArtifactVersion(
                run.getId(), nodeId, artifactKey, path.toString(), scope, kind,
                workspaceFs.fileChecksumOrNull(path), size);
    }

    private record GlobMatch(Path path, String relPath) {}
}
