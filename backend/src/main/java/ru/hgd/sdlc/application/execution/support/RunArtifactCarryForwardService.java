package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

@Service
public class RunArtifactCarryForwardService {
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ArtifactPathResolver artifactPathResolver;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ReworkAuditSourceResolver reworkSources;

    @Autowired
    public RunArtifactCarryForwardService(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ArtifactPathResolver artifactPathResolver,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            ReworkAuditSourceResolver reworkSources
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactPathResolver = artifactPathResolver;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.reworkSources = reworkSources;
    }

    public RunArtifactCarryForwardService(ExecutionNodeExecutionRepository nodeExecutionRepository,
            ArtifactPathResolver artifactPathResolver, RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort) {
        this(nodeExecutionRepository, artifactPathResolver, runWorkspacePaths, workspacePort, null);
    }

    public void carryForwardRunScopedProducedArtifacts(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            AttemptArtifactPolicy policy
    ) {
        if (!policy.reworkKeepChanges()) {
            return;
        }
        NodeExecutionEntity previousSuccessfulAttempt = (run.usesPerAttemptCheckpoints()
                ? reworkSources.forAttempt(run.getId(), node.getId(), execution.getId())
                        .flatMap(source -> nodeExecutionRepository.findById(source.targetExecutionId()))
                        .filter(candidate -> run.getId().equals(candidate.getRunId())
                                && node.getId().equals(candidate.getNodeId())
                                && candidate.getStatus() == NodeExecutionStatus.SUCCEEDED)
                : nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED))
                .orElseThrow(() -> new RunStepService.NodeFailureException(
                        "REWORK_BASELINE_MISSING",
                        "Previous successful attempt not found for keep rework: " + node.getId(),
                        false
                ));
        List<PathRequirement> producedArtifacts = node.getProducedArtifacts() == null ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : producedArtifacts) {
            if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                continue;
            }
            if ("project".equals(artifactPathResolver.defaultScope(requirement.getScope()))) {
                continue;
            }
            if (runWorkspacePaths.isGlobPattern(requirement.getPath())) {
                copyGlobMatches(run, previousSuccessfulAttempt, execution, requirement);
            } else {
                copyExplicitPath(run, previousSuccessfulAttempt, execution, requirement);
            }
        }
    }

    private void copyGlobMatches(
            RunEntity run,
            NodeExecutionEntity previousSuccessfulAttempt,
            NodeExecutionEntity currentExecution,
            PathRequirement requirement
    ) {
        Path previousBase = runWorkspacePaths.resolveNodeExecutionRoot(run, previousSuccessfulAttempt);
        Path currentBase = runWorkspacePaths.resolveNodeExecutionRoot(run, currentExecution);
        List<Path> matches;
        try {
            matches = workspacePort.glob(previousBase, requirement.getPath()).stream()
                    .filter(match -> !isPreviousTurnPath(previousBase.relativize(match).toString()))
                    .toList();
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "REWORK_BASELINE_COPY_FAILED",
                    "Failed to evaluate run artifact baseline glob: " + requirement.getPath(),
                    false
            );
        }
        if (Boolean.TRUE.equals(requirement.getRequired()) && matches.isEmpty()) {
            throw new RunStepService.NodeFailureException(
                    "REWORK_BASELINE_MISSING",
                    "Required run-scoped produced artifact baseline missing for keep rework: " + requirement.getPath(),
                    false
            );
        }
        for (Path match : matches) {
            Path target = currentBase.resolve(previousBase.relativize(match)).normalize();
            copy(match, target);
        }
    }

    private void copyExplicitPath(
            RunEntity run,
            NodeExecutionEntity previousSuccessfulAttempt,
            NodeExecutionEntity currentExecution,
            PathRequirement requirement
    ) {
        if (isPreviousTurnPath(requirement.getPath())) {
            return;
        }
        Path previousPath = artifactPathResolver.resolveProducedArtifactPath(
                run,
                previousSuccessfulAttempt,
                requirement.getScope(),
                requirement.getPath()
        );
        if (!workspacePort.exists(previousPath)) {
            if (Boolean.TRUE.equals(requirement.getRequired())) {
                throw new RunStepService.NodeFailureException(
                        "REWORK_BASELINE_MISSING",
                        "Required run-scoped produced artifact baseline missing for keep rework: " + requirement.getPath(),
                        false
                );
            }
            return;
        }
        Path currentPath = artifactPathResolver.resolveProducedArtifactPath(
                run,
                currentExecution,
                requirement.getScope(),
                requirement.getPath()
        );
        copy(previousPath, currentPath);
    }

    private boolean isPreviousTurnPath(String path) {
        return AiClarificationPaths.isAttemptServicePath(path)
                || Path.of(path).normalize().toString().equals("step-summary.json");
    }

    private void copy(Path source, Path target) {
        try {
            if (target.getParent() != null) {
                workspacePort.createDirectories(target.getParent());
            }
            workspacePort.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "REWORK_BASELINE_COPY_FAILED",
                    "Failed to copy run-scoped produced artifact baseline: " + source,
                    false
            );
        }
    }
}
