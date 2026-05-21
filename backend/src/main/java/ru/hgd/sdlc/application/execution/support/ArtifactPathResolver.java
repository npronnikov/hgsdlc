package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

@Component
public class ArtifactPathResolver {

    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final WorkspacePort workspacePort;

    public ArtifactPathResolver(
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkspacePort workspacePort
    ) {
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.workspacePort = workspacePort;
    }

    public ArtifactScope toArtifactScope(String scopeRaw) {
        return "project".equals(defaultScope(scopeRaw)) ? ArtifactScope.PROJECT : ArtifactScope.RUN;
    }

    public String defaultScope(String scopeRaw) {
        String normalized = TextUtil.normalize(scopeRaw);
        return "project".equals(normalized) ? "project" : "run";
    }

    public boolean isProducedArtifactDeclared(NodeModel sourceNode, String artifactPath, String scope) {
        if (sourceNode == null || sourceNode.getProducedArtifacts() == null || artifactPath == null
                || artifactPath.isBlank()) {
            return false;
        }
        for (PathRequirement requirement : sourceNode.getProducedArtifacts()) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if (!artifactPath.equals(requirement.getPath())) {
                continue;
            }
            if (!scope.equals(defaultScope(requirement.getScope()))) {
                continue;
            }
            return true;
        }
        return false;
    }

    public String artifactKeyForPath(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = fileName.lastIndexOf('.');
        String key = dot > 0 ? fileName.substring(0, dot) : fileName;
        String trimmed = TextUtil.trimToNull(key);
        return trimmed == null ? "artifact" : trimmed;
    }

    public String artifactKeyForGlobMatch(String relativePath) {
        String normalized = relativePath.replace('\\', '/');
        if (normalized.length() <= 255) {
            return normalized;
        }
        String hash = ChecksumUtil.sha256(normalized).substring(0, 8);
        return normalized.substring(0, 255 - 1 - hash.length()) + "#" + hash;
    }

    public Path resolveProducedArtifactPath(RunEntity run, NodeExecutionEntity execution, String scopeRaw,
            String fileName) {
        if ("project".equals(defaultScope(scopeRaw))) {
            return runWorkspacePaths.resolvePath(run, scopeRaw, fileName);
        }
        Path nodeDir = runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
        Path resolved = nodeDir.resolve(fileName).normalize();
        if (!resolved.startsWith(nodeDir)) {
            throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Path escapes node dir: " + fileName, false);
        }
        return resolved;
    }

    public Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        if ("project".equals(defaultScope(scopeRaw))) {
            if (runWorkspacePaths.isGlobPattern(fileName)) {
                return resolveArtifactRefGlobMatch(runWorkspacePaths.resolveProjectRoot(run), fileName);
            }
            return runWorkspacePaths.resolvePath(run, "project", fileName);
        }
        if (sourceNodeId == null || sourceNodeId.isBlank()) {
            throw new RunStepService.NodeFailureException("MISSING_EXECUTION_CONTEXT",
                    "node_id is required for run-scoped artifact_ref", false);
        }
        NodeExecutionEntity sourceExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        run.getId(), sourceNodeId, NodeExecutionStatus.SUCCEEDED)
                .orElse(null);
        if (sourceExecution == null) {
            return null;
        }
        Path nodeDir = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve("nodes")
                .resolve(sourceExecution.getNodeId())
                .resolve("attempt-" + sourceExecution.getAttemptNo());
        if (runWorkspacePaths.isGlobPattern(fileName)) {
            return resolveArtifactRefGlobMatch(nodeDir, fileName);
        }
        return nodeDir.resolve(fileName).normalize();
    }

    public Path resolveArtifactRefGlobMatch(Path base, String pattern) {
        List<Path> matches;
        try {
            matches = workspacePort.glob(base, pattern).stream()
                    .map((path) -> path.toAbsolutePath().normalize())
                    .filter((path) -> path.startsWith(base))
                    .sorted((left, right) -> left.toString().compareTo(right.toString()))
                    .toList();
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "MISSING_EXECUTION_CONTEXT",
                    "Failed to resolve artifact_ref glob: " + pattern,
                    false);
        }
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            throw new RunStepService.NodeFailureException(
                    "MISSING_EXECUTION_CONTEXT",
                    "artifact_ref glob is ambiguous: " + pattern + " (matches: " + matches.size() + ")",
                    false);
        }
        return matches.getFirst();
    }
}
