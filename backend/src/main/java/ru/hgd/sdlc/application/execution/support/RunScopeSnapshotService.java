package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class RunScopeSnapshotService {

    private static final Pattern NODE_ATTEMPT_PATH = Pattern.compile("^nodes/([^/]+)/attempt-(\\d+)/.+$");

    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final ArtifactPathResolver artifactPathResolver;

    public RunScopeSnapshotService(
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            WorkspaceFs workspaceFs,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateDecisionPolicyService gateDecisionPolicyService,
            ArtifactPathResolver artifactPathResolver
    ) {
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.workspaceFs = workspaceFs;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.artifactPathResolver = artifactPathResolver;
    }

    public List<RunScopeChangeEntry> listRunScopeChanges(RunEntity run) {
        return listRunScopeChanges(run, null);
    }

    public List<RunScopeChangeEntry> listRunScopeChanges(RunEntity run, NodeExecutionEntity currentGateExecution) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runRoot);
        if (!workspacePort.exists(runScopeRoot)) {
            return List.of();
        }
        List<NodeExecutionEntity> executions = currentGateExecution == null && !run.usesPerAttemptCheckpoints()
                ? List.of() : nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId());
        List<NodeExecutionEntity> reviewedExecutions = allowedExecutions(run, currentGateExecution, executions);
        Set<NodeAttemptKey> allowedAttempts = currentGateExecution == null && !run.usesPerAttemptCheckpoints()
                ? null : reviewedExecutions.stream().map(this::nodeAttemptKey)
                        .collect(java.util.stream.Collectors.toSet());
        Set<String> referencedSources = referencedRunSources(run, currentGateExecution, reviewedExecutions,
                executions, runScopeRoot);
        try {
            // The recursive scan is intentionally bounded to this run's .hgsdlc scope; per-file checksums stream in
            // fixed-size chunks so artifact size does not become checksum heap usage.
            return workspacePort.listRegularFilesRecursively(runScopeRoot).stream()
                    .map(path -> path.toAbsolutePath().normalize())
                    .filter(path -> path.startsWith(runScopeRoot))
                    .map(path -> new RunScopeFile(path, runScopeRoot.relativize(path).toString().replace('\\', '/')))
                    .filter(file -> !isNoisyRuntimePath(file.relativePath()))
                    .filter(file -> allowedAttempts == null
                            || allowedAttempts.contains(nodeAttemptKey(file.relativePath()))
                            || referencedSources.contains(file.relativePath()))
                    .map(file -> toChange(file.relativePath(), file.path()))
                    .sorted(Comparator.comparing(RunScopeChangeEntry::path))
                    .toList();
        } catch (IOException ex) {
            throw new ValidationException("Failed to list run-scope files: " + runScopeRoot);
        }
    }

    private List<NodeExecutionEntity> allowedExecutions(RunEntity run, NodeExecutionEntity currentGateExecution,
            List<NodeExecutionEntity> executions) {
        UUID runId = run.getId();
        Instant upperBound = currentGateExecution == null ? null : currentGateExecution.getStartedAt();
        Instant lowerBound = currentGateExecution == null ? null : previousGateClosedAt(runId, upperBound);
        Map<String, NodeExecutionEntity> latestByNode = new LinkedHashMap<>();
        for (NodeExecutionEntity execution : executions) {
            if (execution == null || execution.getStartedAt() == null) {
                continue;
            }
            boolean currentWaitingGate = currentGateExecution == null
                    && execution.getStatus() == NodeExecutionStatus.WAITING_GATE
                    && execution.getNodeId().equals(run.getCurrentNodeId());
            if (execution.getStatus() != NodeExecutionStatus.SUCCEEDED && !currentWaitingGate) {
                continue;
            }
            if (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(execution.getCurrentLine())) {
                continue;
            }
            if (lowerBound != null && !execution.getStartedAt().isAfter(lowerBound)) {
                continue;
            }
            if (upperBound != null && !execution.getStartedAt().isBefore(upperBound)) {
                continue;
            }
            latestByNode.put(execution.getNodeId(), execution);
        }
        return List.copyOf(latestByNode.values());
    }

    private Set<String> referencedRunSources(RunEntity run, NodeExecutionEntity gate,
            List<NodeExecutionEntity> reviewedExecutions, List<NodeExecutionEntity> executions, Path runScopeRoot) {
        if (gate == null || gate.getStartedAt() == null) {
            return Set.of();
        }
        List<NodeModel> nodes = gateDecisionPolicyService.parseFlowSnapshot(run).getNodes();
        if (nodes == null) {
            return Set.of();
        }
        List<NodeExecutionEntity> consumers = new ArrayList<>(reviewedExecutions);
        consumers.add(gate);
        Set<String> result = new HashSet<>();
        for (NodeExecutionEntity consumer : consumers) {
            NodeModel node = nodes.stream().filter(candidate -> consumer.getNodeId().equals(candidate.getId()))
                    .findFirst().orElse(null);
            if (node == null || node.getExecutionContext() == null) {
                continue;
            }
            for (ExecutionContextEntry entry : node.getExecutionContext()) {
                if (entry == null || !"artifact_ref".equals(TextUtil.normalize(entry.getType()))
                        || !"run".equals(artifactPathResolver.defaultScope(entry.getScope()))
                        || TextUtil.trimToNull(entry.getNodeId()) == null || TextUtil.trimToNull(entry.getPath()) == null) {
                    continue;
                }
                // Resolve the attempt available to this consumer, not a later rerun of its producer.
                NodeExecutionEntity source = executions.stream()
                        .filter(execution -> execution != null && entry.getNodeId().equals(execution.getNodeId()))
                        .filter(execution -> execution.getStatus() == NodeExecutionStatus.SUCCEEDED)
                        .filter(execution -> !run.usesPerAttemptCheckpoints() || Boolean.TRUE.equals(execution.getCurrentLine()))
                        .filter(execution -> execution.getStartedAt() != null
                                && execution.getStartedAt().isBefore(consumer.getStartedAt()))
                        .filter(execution -> execution.getFinishedAt() == null
                                || !execution.getFinishedAt().isAfter(consumer.getStartedAt()))
                        .max(Comparator.comparingInt(NodeExecutionEntity::getAttemptNo)).orElse(null);
                if (source == null) {
                    continue;
                }
                Path resolved = artifactPathResolver.resolveRunArtifactRefPath(run, source, entry.getPath());
                if (resolved == null || !resolved.toAbsolutePath().normalize().startsWith(runScopeRoot)) {
                    continue;
                }
                String relative = runScopeRoot.relativize(resolved.toAbsolutePath().normalize()).toString().replace('\\', '/');
                if (nodeAttemptKey(source).equals(nodeAttemptKey(relative))) {
                    result.add(relative);
                }
            }
        }
        return result;
    }

    private NodeAttemptKey nodeAttemptKey(NodeExecutionEntity execution) {
        return new NodeAttemptKey(execution.getNodeId(), execution.getAttemptNo());
    }

    private Instant previousGateClosedAt(UUID runId, Instant currentGateStartedAt) {
        return gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).stream()
                .filter(gate -> gate.getGateKind() != GateKind.AI_CLARIFICATION)
                .map(GateInstanceEntity::getClosedAt)
                .filter(closedAt -> closedAt != null)
                .filter(closedAt -> currentGateStartedAt == null || !closedAt.isAfter(currentGateStartedAt))
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    private NodeAttemptKey nodeAttemptKey(String path) {
        Matcher matcher = NODE_ATTEMPT_PATH.matcher(path);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return new NodeAttemptKey(matcher.group(1), Integer.parseInt(matcher.group(2)));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private RunScopeChangeEntry toChange(String relative, Path path) {
        return new RunScopeChangeEntry(
                relative,
                "present",
                workspaceFs.fileSize(path),
                workspaceFs.runScopeChecksumOrNull(path)
        );
    }

    private boolean isNoisyRuntimePath(String path) {
        if (!path.startsWith("nodes/")) {
            return true;
        }
        return path.endsWith("/agent.stdout.log")
                || path.endsWith("/agent.stderr.log")
                || path.endsWith("/command.stdout.log")
                || path.endsWith("/command.stderr.log")
                || path.endsWith("/prompt.md")
                || path.endsWith("/step-summary.json")
                || path.contains("/checkpoint_");
    }

    private record NodeAttemptKey(String nodeId, int attemptNo) {
    }

    private record RunScopeFile(Path path, String relativePath) {
    }
}
