package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ProducedArtifactValidationContext {
    private final RunEntity run;
    private final NodeExecutionEntity execution;
    private final PathRequirement requirement;
    private final Path explicitPath;
    private final Path globBase;
    private final String globPattern;
    private final Map<String, String> beforeGlobSnapshot;
    private final String beforeExplicitChecksum;
    private final boolean failOnMissingDeclaredOutput;
    private final int maxGlobMatchesPerPattern;
    private final ArtifactPathResolver artifactPathResolver;
    private final WorkspaceFs workspaceFs;
    private final WorkspacePort workspacePort;
    private final ArtifactRecorder artifactRecorder;
    private final ValidationAuditRecorder validationAuditRecorder;

    public ProducedArtifactValidationContext(
            RunEntity run,
            NodeExecutionEntity execution,
            PathRequirement requirement,
            Path explicitPath,
            Path globBase,
            String globPattern,
            Map<String, String> beforeGlobSnapshot,
            String beforeExplicitChecksum,
            boolean failOnMissingDeclaredOutput,
            int maxGlobMatchesPerPattern,
            ArtifactPathResolver artifactPathResolver,
            WorkspaceFs workspaceFs,
            WorkspacePort workspacePort,
            ArtifactRecorder artifactRecorder,
            ValidationAuditRecorder validationAuditRecorder
    ) {
        this.run = run;
        this.execution = execution;
        this.requirement = requirement;
        this.explicitPath = explicitPath;
        this.globBase = globBase;
        this.globPattern = globPattern;
        this.beforeGlobSnapshot = beforeGlobSnapshot;
        this.beforeExplicitChecksum = beforeExplicitChecksum;
        this.failOnMissingDeclaredOutput = failOnMissingDeclaredOutput;
        this.maxGlobMatchesPerPattern = maxGlobMatchesPerPattern;
        this.artifactPathResolver = artifactPathResolver;
        this.workspaceFs = workspaceFs;
        this.workspacePort = workspacePort;
        this.artifactRecorder = artifactRecorder;
        this.validationAuditRecorder = validationAuditRecorder;
    }

    public PathRequirement requirement() {
        return requirement;
    }

    public boolean required() {
        return Boolean.TRUE.equals(requirement.getRequired());
    }

    public boolean failOnMissingDeclaredOutput() {
        return failOnMissingDeclaredOutput;
    }

    public Path explicitPath() {
        return explicitPath;
    }

    public String beforeExplicitChecksum() {
        return beforeExplicitChecksum;
    }

    public Map<String, String> beforeGlobSnapshot() {
        return beforeGlobSnapshot;
    }

    public boolean exists(Path path) {
        return !isReservedExplicitPath() && workspacePort.exists(path);
    }

    public String checksum(Path path) {
        return isReservedExplicitPath() ? null : workspaceFs.fileChecksumOrNull(path);
    }

    public List<Path> globMatches() {
        String pattern = globPattern == null ? requirement.getPath() : globPattern;
        try {
            List<Path> matches = workspacePort.glob(globBase, pattern);
            if (isRunScope()) {
                matches = matches.stream()
                        .filter(match -> !AiClarificationPaths.isAttemptServicePath(relativeToBase(match)))
                        .toList();
            }
            if (matches.size() > maxGlobMatchesPerPattern) {
                throw new RunStepService.NodeFailureException(
                        "GLOB_RESULT_TOO_LARGE",
                        "Glob pattern matched more than " + maxGlobMatchesPerPattern + " files: " + requirement.getPath(),
                        true
                );
            }
            return matches;
        } catch (IOException e) {
            throw new RunStepService.NodeFailureException(
                    "NODE_VALIDATION_FAILED",
                    "Glob evaluation failed for: " + requirement.getPath(),
                    true
            );
        }
    }

    private boolean isReservedExplicitPath() {
        return explicitPath != null && isRunScope() && AiClarificationPaths.isAttemptServicePath(requirement.getPath());
    }

    private boolean isRunScope() {
        return !"project".equals(artifactPathResolver.defaultScope(requirement.getScope()));
    }

    public String relativeToBase(Path match) {
        return globBase.relativize(match).toString().replace('\\', '/');
    }

    public List<Path> findNewOrChangedGlobMatches() {
        List<Path> changed = new ArrayList<>();
        for (Path match : globMatches()) {
            String rel = relativeToBase(match);
            String beforeChecksum = beforeGlobSnapshot == null ? null : beforeGlobSnapshot.get(rel);
            String afterChecksum = checksum(match);
            boolean isNew = beforeChecksum == null && afterChecksum != null;
            boolean isChanged = beforeChecksum != null && afterChecksum != null && !beforeChecksum.equals(afterChecksum);
            if (isNew || isChanged) {
                changed.add(match);
            }
        }
        return changed;
    }

    public void recordExplicit(Path path) {
        artifactRecorder.record(
                run,
                execution.getNodeId(),
                artifactPathResolver.artifactKeyForPath(requirement.getPath()),
                path,
                artifactPathResolver.toArtifactScope(requirement.getScope()),
                ArtifactKind.PRODUCED
        );
    }

    public void recordGlobMatches(List<Path> matches) {
        for (Path match : matches) {
            artifactRecorder.record(
                    run,
                    execution.getNodeId(),
                    artifactPathResolver.artifactKeyForGlobMatch(relativeToBase(match)),
                    match,
                    artifactPathResolver.toArtifactScope(requirement.getScope()),
                    ArtifactKind.PRODUCED
            );
        }
    }

    public void fail(String message) {
        throw new RunStepService.NodeFailureException("NODE_VALIDATION_FAILED", message, true);
    }

    public void auditIgnored(String validationType, String message) {
        validationAuditRecorder.record(
                run,
                execution,
                requirement,
                validationType,
                message
        );
    }

    @FunctionalInterface
    public interface ArtifactRecorder {
        void record(RunEntity run, String nodeId, String artifactKey, Path path, ArtifactScope scope, ArtifactKind kind);
    }

    @FunctionalInterface
    public interface ValidationAuditRecorder {
        void record(RunEntity run, NodeExecutionEntity execution, PathRequirement requirement, String validationType, String message);
    }
}
