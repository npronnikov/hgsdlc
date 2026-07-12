package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

@Component
public class ArtifactPathResolver {

    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final WorkspacePort workspacePort;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ProjectWorkspacePathResolver projectWorkspacePathResolver;

    public ArtifactPathResolver(
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            WorkspacePort workspacePort,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ProjectWorkspacePathResolver projectWorkspacePathResolver
    ) {
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.workspacePort = workspacePort;
        this.artifactVersionRepository = artifactVersionRepository;
        this.projectWorkspacePathResolver = projectWorkspacePathResolver;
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
            return projectWorkspacePathResolver.resolveProjectPath(run, fileName).absolutePath();
        }
        Path nodeDir = runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
        Path resolved = nodeDir.resolve(fileName).normalize();
        if (!resolved.startsWith(nodeDir)) {
            throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Path escapes node dir: " + fileName, false);
        }
        return resolved;
    }

    public ProjectWorkspacePathResolution resolveProjectProducedArtifactGlob(RunEntity run, String fileName) {
        return projectWorkspacePathResolver.resolveProjectGlob(run, fileName);
    }

    public Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        if ("project".equals(defaultScope(scopeRaw))) {
            if (runWorkspacePaths.isGlobPattern(fileName)) {
                ProjectWorkspacePathResolution resolvedGlob =
                        projectWorkspacePathResolver.resolveProjectGlob(run, fileName);
                if (sourceNodeId != null && !sourceNodeId.isBlank()) {
                    return resolveArtifactRefGlobMatchFromDb(
                            run.getId(), sourceNodeId, resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
                }
                return resolveArtifactRefGlobMatch(resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
            }
            return projectWorkspacePathResolver.resolveProjectPath(run, fileName).absolutePath();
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
        List<Path> matches = resolveGlobMatches(base, pattern);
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

    private Path resolveArtifactRefGlobMatchFromDb(
            UUID runId, String nodeId, Path projectRoot, String relativeGlobPattern) {
        List<Path> matches = resolveDbGlobMatches(runId, nodeId, projectRoot, relativeGlobPattern);
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            throw new RunStepService.NodeFailureException(
                    "MISSING_EXECUTION_CONTEXT",
                    "artifact_ref glob matched multiple DB records for node " + nodeId
                            + ": " + relativeGlobPattern + " (matches: " + matches.size() + ")",
                    false);
        }
        return matches.getFirst();
    }

    public List<Path> resolveExpectedMutationCandidatePaths(RunEntity run, PathRequirement requirement) {
        if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
            return List.of();
        }
        if (!runWorkspacePaths.isGlobPattern(requirement.getPath())) {
            if ("project".equals(defaultScope(requirement.getScope()))) {
                return List.of(projectWorkspacePathResolver.resolveProjectPath(run, requirement.getPath()).absolutePath());
            }
            return List.of(runWorkspacePaths.resolvePath(run, requirement.getScope(), requirement.getPath()));
        }
        if (!"project".equals(defaultScope(requirement.getScope()))) {
            Path base = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));
            return resolveGlobMatches(base, requirement.getPath());
        }
        ProjectWorkspacePathResolution resolvedGlob =
                projectWorkspacePathResolver.resolveProjectGlob(run, requirement.getPath());
        if (requirement.getNodeId() != null && !requirement.getNodeId().isBlank()) {
            return resolveDbGlobMatches(
                    run.getId(), requirement.getNodeId(), resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
        }
        return resolveGlobMatches(resolvedGlob.repoRoot(), resolvedGlob.repoRelativePath());
    }

    private List<Path> resolveGlobMatches(Path base, String pattern) {
        try {
            return workspacePort.glob(base, pattern).stream()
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
    }

    private List<Path> resolveDbGlobMatches(
            UUID runId, String nodeId, Path projectRoot, String relativeGlobPattern) {
        NodeExecutionEntity sourceExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, nodeId, NodeExecutionStatus.SUCCEEDED)
                .orElse(null);
        if (sourceExecution == null) {
            return List.of();
        }
        List<ArtifactVersionEntity> candidates =
                artifactVersionRepository.findByRunIdAndNodeIdAndKind(runId, nodeId, ArtifactKind.PRODUCED);

        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + relativeGlobPattern);

        return candidates.stream()
                .filter(av -> wasRecordedDuringExecution(av, sourceExecution))
                .map(av -> Path.of(av.getPath()).toAbsolutePath().normalize())
                .filter(abs -> abs.startsWith(projectRoot))
                .filter(abs -> workspacePort.exists(abs) && !workspacePort.isDirectory(abs))
                .map(abs -> projectRoot.relativize(abs))
                .filter(matcher::matches)
                .map(rel -> projectRoot.resolve(rel).normalize())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))
                .stream()
                .sorted(Comparator.comparing(Path::toString))
                .toList();
    }

    private boolean wasRecordedDuringExecution(ArtifactVersionEntity artifact, NodeExecutionEntity execution) {
        if (artifact.getCreatedAt() == null || execution.getStartedAt() == null) {
            return false;
        }
        if (artifact.getCreatedAt().isBefore(execution.getStartedAt())) {
            return false;
        }
        return execution.getFinishedAt() == null || !artifact.getCreatedAt().isAfter(execution.getFinishedAt());
    }
}
