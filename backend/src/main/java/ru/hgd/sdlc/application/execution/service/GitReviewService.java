package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class GitReviewService {
    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TEAM_MEMBER.name());

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunBranchSyncService runBranchSyncService;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final RunGitReviewCore gitReviewCore;

    public GitReviewService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RunGitReviewCore gitReviewCore
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runBranchSyncService = runBranchSyncService;
        this.artifactVersionRepository = artifactVersionRepository;
        this.gitReviewCore = gitReviewCore;
    }

    @Transactional(readOnly = true)
    public GateChangesResult collectGateChanges(UUID gateId, User user) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, gate.getNodeId());
        enforceGateRole(node, user);
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            return collectTakeoverGateChanges(gate, run);
        }
        List<GitChangeEntry> changes = listGitChanges(run);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            changes = excludeCurrentHumanInputEditableArtifacts(gate, changes);
        }
        String statusLabel = gate.getGateKind() == GateKind.HUMAN_INPUT ? "Awaiting input" : "Ready for review";
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        String focusFilePath = resolveFocusFilePath(gate, run, changes);
        return new GateChangesResult(
                gate.getId(),
                run.getId(),
                gate.getGateKind().name().toLowerCase(Locale.ROOT),
                gate.getStatus().name().toLowerCase(Locale.ROOT),
                statusLabel,
                changes,
                changes.size(),
                added,
                removed,
                focusFilePath,
                null,
                null
        );
    }

    private List<GitChangeEntry> excludeCurrentHumanInputEditableArtifacts(
            GateInstanceEntity gate,
            List<GitChangeEntry> changes
    ) {
        if (changes.isEmpty()) {
            return changes;
        }
        Set<String> editablePaths = extractHumanInputEditableWorkspacePaths(gate.getPayloadJson());
        if (editablePaths.isEmpty()) {
            return changes;
        }
        return changes.stream()
                .filter((change) -> change != null && !editablePaths.contains(TextUtil.trimToNull(change.path())))
                .toList();
    }

    private Set<String> extractHumanInputEditableWorkspacePaths(String payloadJson) {
        String normalizedPayload = TextUtil.trimToNull(payloadJson);
        if (normalizedPayload == null) {
            return Set.of();
        }
        try {
            JsonNode payload = objectMapper.readTree(normalizedPayload);
            JsonNode artifacts = payload.get("human_input_artifacts");
            if (artifacts == null || !artifacts.isArray() || artifacts.isEmpty()) {
                return Set.of();
            }
            Set<String> result = new LinkedHashSet<>();
            for (JsonNode artifact : artifacts) {
                String workspacePath = TextUtil.trimToNull(artifact.path("workspace_path").asText(null));
                if (workspacePath != null) {
                    result.add(workspacePath);
                }
            }
            return result;
        } catch (Exception ex) {
            return Set.of();
        }
    }

    private String resolveFocusFilePath(GateInstanceEntity gate, RunEntity run, List<GitChangeEntry> changes) {
        if (changes.isEmpty()) {
            return null;
        }
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            return resolveApprovalFocus(run, changes);
        }
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            return resolveInputFocus(gate, changes);
        }
        return changes.get(0).path();
    }

    private String resolveApprovalFocus(RunEntity run, List<GitChangeEntry> changes) {
        Path projectRoot = resolveProjectRoot(run);
        Set<String> changePaths = changes.stream()
                .map(GitChangeEntry::path)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Optional<String> runScopeFocus = artifactVersionRepository
                .findByRunIdOrderByCreatedAtDesc(run.getId()).stream()
                .filter((a) -> a.getScope() == ArtifactScope.RUN && a.getKind() == ArtifactKind.PRODUCED)
                .map((a) -> toRelativePathSafe(a.getPath(), projectRoot))
                .filter(Optional::isPresent)
                .map(Optional::get)
                .filter(changePaths::contains)
                .findFirst();
        if (runScopeFocus.isPresent()) {
            return runScopeFocus.get();
        }

        return changes.stream()
                .filter((c) -> "modified".equals(c.status()) && !c.binary())
                .map(GitChangeEntry::path)
                .findFirst()
                .orElse(changes.get(0).path());
    }

    private String resolveInputFocus(GateInstanceEntity gate, List<GitChangeEntry> changes) {
        String payloadJson = TextUtil.trimToNull(gate.getPayloadJson());
        if (payloadJson == null) {
            return changes.get(0).path();
        }
        try {
            JsonNode payload = objectMapper.readTree(payloadJson);
            JsonNode artifacts = payload.get("human_input_artifacts");
            if (artifacts == null || !artifacts.isArray() || artifacts.isEmpty()) {
                return changes.get(0).path();
            }
            Set<String> changePaths = changes.stream()
                    .map(GitChangeEntry::path)
                    .collect(Collectors.toSet());

            for (JsonNode artifact : artifacts) {
                if (artifact.path("required").asBoolean(false)) {
                    String workspacePath = TextUtil.trimToNull(artifact.path("workspace_path").asText(null));
                    if (workspacePath != null && changePaths.contains(workspacePath)) {
                        return workspacePath;
                    }
                }
            }
            for (JsonNode artifact : artifacts) {
                String workspacePath = TextUtil.trimToNull(artifact.path("workspace_path").asText(null));
                if (workspacePath != null && changePaths.contains(workspacePath)) {
                    return workspacePath;
                }
            }
            return changes.get(0).path();
        } catch (Exception ex) {
            return changes.get(0).path();
        }
    }

    private Optional<String> toRelativePathSafe(String absolutePath, Path projectRoot) {
        try {
            Path abs = Path.of(absolutePath).normalize();
            if (!abs.startsWith(projectRoot)) {
                return Optional.empty();
            }
            return Optional.of(projectRoot.relativize(abs).toString().replace('\\', '/'));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    @Transactional(readOnly = true)
    public GateDiffResult buildGateDiff(UUID gateId, String path, String reviewHeadSha, User user) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, gate.getNodeId());
        enforceGateRole(node, user);
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            return buildTakeoverGateDiff(gate, run, path, reviewHeadSha);
        }
        RunGitReviewCore.FileDiff fileDiff = gitReviewCore.buildFileDiff(
                run,
                new RunGitReviewCore.WorkingTreeBase("HEAD"),
                path
        );
        return new GateDiffResult(
                gate.getId(),
                run.getId(),
                fileDiff.path(),
                fileDiff.patch(),
                fileDiff.originalContent(),
                fileDiff.modifiedContent()
        );
    }

    /** Working-tree changes against HEAD; used by gate review and gate payload building. */
    public List<GitChangeEntry> listGitChanges(RunEntity run) {
        return gitReviewCore.listChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD"));
    }

    private GateChangesResult collectTakeoverGateChanges(GateInstanceEntity gate, RunEntity run) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        if (metadata.localMode()) {
            List<GitChangeEntry> changes = gitReviewCore.listChanges(
                    run,
                    new RunGitReviewCore.WorkingTreeBase(metadata.baseHeadSha())
            );
            return buildTakeoverChangesResult(gate, run, changes, metadata.baseHeadSha(), null, "Review local takeover changes");
        }
        TakeoverReviewState reviewState = fetchTakeoverReviewState(gate, run);
        List<GitChangeEntry> changes = gitReviewCore.listChanges(
                run,
                new RunGitReviewCore.RangeBase(reviewState.baseHeadSha(), reviewState.reviewHeadSha())
        );
        return buildTakeoverChangesResult(gate, run, changes, reviewState.baseHeadSha(), reviewState.reviewHeadSha(), "Review human changes");
    }

    private GateChangesResult buildTakeoverChangesResult(
            GateInstanceEntity gate,
            RunEntity run,
            List<GitChangeEntry> changes,
            String baseHeadSha,
            String reviewHeadSha,
            String nonEmptyStatusLabel
    ) {
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        String focusFilePath = changes.stream()
                .filter((c) -> "modified".equals(c.status()) && !c.binary())
                .map(GitChangeEntry::path)
                .findFirst()
                .orElse(changes.isEmpty() ? null : changes.get(0).path());
        String statusLabel = changes.isEmpty() ? "Diff is empty for now" : nonEmptyStatusLabel;
        return new GateChangesResult(
                gate.getId(),
                run.getId(),
                gate.getGateKind().name().toLowerCase(Locale.ROOT),
                gate.getStatus().name().toLowerCase(Locale.ROOT),
                statusLabel,
                changes,
                changes.size(),
                added,
                removed,
                focusFilePath,
                baseHeadSha,
                reviewHeadSha
        );
    }

    private GateDiffResult buildTakeoverGateDiff(GateInstanceEntity gate, RunEntity run, String path, String reviewHeadSha) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        RunGitReviewCore.FileDiff fileDiff;
        if (metadata.localMode()) {
            fileDiff = gitReviewCore.buildFileDiff(
                    run,
                    new RunGitReviewCore.WorkingTreeBase(metadata.baseHeadSha()),
                    path
            );
        } else {
            TakeoverReviewState reviewState = resolveTakeoverReviewState(gate, run, reviewHeadSha);
            fileDiff = gitReviewCore.buildFileDiff(
                    run,
                    new RunGitReviewCore.RangeBase(reviewState.baseHeadSha(), reviewState.reviewHeadSha()),
                    path
            );
        }
        return new GateDiffResult(
                gate.getId(),
                run.getId(),
                fileDiff.path(),
                fileDiff.patch(),
                fileDiff.originalContent(),
                fileDiff.modifiedContent()
        );
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    private NodeModel requireNode(FlowModel flowModel, String nodeId) {
        if (flowModel.getNodes() == null) {
            throw new ValidationException("Flow nodes are empty");
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (nodeId != null && nodeId.equals(node.getId())) {
                return node;
            }
        }
        throw new ValidationException("Node not found in flow: " + nodeId);
    }

    private void enforceGateRole(NodeModel node, User user) {
        if (isPlatformOperator(user)) {
            return;
        }
        List<String> allowedRoles = resolveAllowedRoles(node);
        if (user == null || !user.hasAnyRoleName(allowedRoles)) {
            throw new ForbiddenException("Actor role is not allowed for this gate");
        }
    }

    private List<String> resolveAllowedRoles(NodeModel node) {
        List<String> configured = node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles();
        List<String> normalized = configured.stream()
                .filter((role) -> role != null && !role.isBlank())
                .map(String::trim)
                .toList();
        if (normalized.isEmpty()) {
            return DEFAULT_GATE_ALLOWED_ROLES;
        }
        return normalized;
    }

    private boolean isPlatformOperator(User user) {
        return user != null && user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR);
    }

    private GateInstanceEntity getGateEntity(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private Path resolveProjectRoot(RunEntity run) {
        return runWorkspacePaths.resolveProjectRoot(run);
    }

    private TakeoverReviewState fetchTakeoverReviewState(GateInstanceEntity gate, RunEntity run) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        String reviewHeadSha = runBranchSyncService.fetchBranch(run, metadata.remoteName(), metadata.branch());
        return new TakeoverReviewState(metadata.baseHeadSha(), reviewHeadSha);
    }

    private TakeoverReviewState resolveTakeoverReviewState(GateInstanceEntity gate, RunEntity run, String reviewHeadSha) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        String resolvedReviewHeadSha = TextUtil.trimToNull(reviewHeadSha);
        if (resolvedReviewHeadSha == null) {
            resolvedReviewHeadSha = runBranchSyncService.fetchBranch(run, metadata.remoteName(), metadata.branch());
        }
        return new TakeoverReviewState(metadata.baseHeadSha(), resolvedReviewHeadSha);
    }

    private TakeoverMetadata parseTakeoverMetadata(GateInstanceEntity gate) {
        String payloadJson = TextUtil.trimToNull(gate.getPayloadJson());
        if (payloadJson == null) {
            throw new ValidationException("Takeover payload is missing");
        }
        try {
            JsonNode payload = objectMapper.readTree(payloadJson);
            String branch = TextUtil.trimToNull(payload.path("takeover_branch").asText(null));
            String baseHeadSha = TextUtil.trimToNull(payload.path("takeover_base_head_sha").asText(null));
            String remoteName = TextUtil.trimToNull(payload.path("takeover_remote_name").asText(null));
            String takeoverMode = TextUtil.trimToNull(payload.path("takeover_mode").asText(null));
            if (branch == null || baseHeadSha == null) {
                throw new ValidationException("Takeover payload is incomplete");
            }
            return new TakeoverMetadata(
                    branch,
                    baseHeadSha,
                    remoteName == null ? "origin" : remoteName,
                    "local".equals(takeoverMode)
            );
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Takeover payload is invalid");
        }
    }

    private record TakeoverMetadata(
            String branch,
            String baseHeadSha,
            String remoteName,
            boolean localMode
    ) {}

    private record TakeoverReviewState(
            String baseHeadSha,
            String reviewHeadSha
    ) {}
}
