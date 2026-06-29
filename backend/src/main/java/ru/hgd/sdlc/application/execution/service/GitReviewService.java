package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class GitReviewService {
    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TECH_APPROVER.name());

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ObjectMapper objectMapper;
    private final SettingsService settingsService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunBranchSyncService runBranchSyncService;
    private final ProcessExecutionPort processExecutionPort;
    private final WorkspacePort workspacePort;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;

    public GitReviewService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ObjectMapper objectMapper,
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            ProcessExecutionPort processExecutionPort,
            WorkspacePort workspacePort,
            ExecutionArtifactVersionRepository artifactVersionRepository
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.objectMapper = objectMapper;
        this.settingsService = settingsService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runBranchSyncService = runBranchSyncService;
        this.processExecutionPort = processExecutionPort;
        this.workspacePort = workspacePort;
        this.artifactVersionRepository = artifactVersionRepository;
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
        String sanitizedPath = sanitizeGitPath(path);
        CommandResult diffResult = runGitQuery(
                run,
                List.of("git", "diff", "--no-color", "--find-renames", "HEAD", "--", sanitizedPath)
        );
        if (diffResult.exitCode() != 0) {
            throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
        }
        String patch = diffResult.stdout();
        if (patch == null || patch.isBlank()) {
            if (isUntrackedPath(run, sanitizedPath)) {
                CommandResult untrackedDiff = runGitQuery(
                        run,
                        List.of("git", "diff", "--no-color", "--no-index", "--", "/dev/null", sanitizedPath)
                );
                if (untrackedDiff.exitCode() == 0 || untrackedDiff.exitCode() == 1) {
                    patch = untrackedDiff.stdout();
                } else {
                    throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
                }
            }
        }
        String originalContent = readHeadFileContent(run, sanitizedPath);
        String modifiedContent = readCurrentFileContent(run, sanitizedPath);
        return new GateDiffResult(
                gate.getId(),
                run.getId(),
                sanitizedPath,
                patch == null ? "" : patch,
                originalContent,
                modifiedContent
        );
    }

    public List<GitChangeEntry> listGitChanges(RunEntity run) {
        CommandResult trackedResult = runGitQuery(
                run,
                List.of("git", "diff", "--name-status", "--find-renames", "HEAD", "--")
        );
        if (trackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read tracked git changes for run: " + run.getId());
        }
        List<TrackedChange> trackedChanges = parseTrackedChanges(trackedResult.stdout());

        String excludedAgentPrefix = resolveExcludedAgentPrefix(run);
        if (excludedAgentPrefix != null && !trackedChanges.isEmpty()) {
            trackedChanges = trackedChanges.stream()
                    .filter((item) -> !isAgentWorkspacePath(item.path(), excludedAgentPrefix))
                    .toList();
        }
        CommandResult numstatResult = runGitQuery(
                run,
                List.of("git", "diff", "--numstat", "--find-renames", "HEAD", "--")
        );
        if (numstatResult.exitCode() != 0) {
            throw new ValidationException("Failed to read git numstat for run: " + run.getId());
        }
        Map<String, GitNumstat> numstatByPath = parseGitNumstat(numstatResult.stdout());

        List<GitChangeEntry> result = new ArrayList<>();
        for (TrackedChange trackedChange : trackedChanges) {
            GitNumstat stat = numstatByPath.get(trackedChange.path());
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            result.add(new GitChangeEntry(trackedChange.path(), trackedChange.status(), added, removed, binary));
        }

        CommandResult untrackedResult = runGitQuery(run, List.of("git", "ls-files", "--others", "--exclude-standard"));
        if (untrackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read untracked git changes for run: " + run.getId());
        }
        List<String> untrackedPaths = parseUntrackedPaths(untrackedResult.stdout());
        if (excludedAgentPrefix != null) {
            untrackedPaths = untrackedPaths.stream()
                    .filter((path) -> !isAgentWorkspacePath(path, excludedAgentPrefix))
                    .toList();
        }
        for (String path : untrackedPaths) {
            if (result.stream().anyMatch((entry) -> path.equals(entry.path()))) {
                continue;
            }
            GitNumstat stat = readUntrackedNumstat(run, path);
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            result.add(new GitChangeEntry(path, "untracked", added, removed, binary));
        }

        return result;
    }

    private GateChangesResult collectTakeoverGateChanges(GateInstanceEntity gate, RunEntity run) {
        TakeoverReviewState reviewState = fetchTakeoverReviewState(gate, run);
        List<GitChangeEntry> changes = listGitRangeChanges(run, reviewState.baseHeadSha(), reviewState.reviewHeadSha());
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        String focusFilePath = changes.stream()
                .filter((c) -> "modified".equals(c.status()) && !c.binary())
                .map(GitChangeEntry::path)
                .findFirst()
                .orElse(changes.isEmpty() ? null : changes.get(0).path());
        String statusLabel = changes.isEmpty() ? "No human commits pushed yet" : "Review human changes";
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
                reviewState.baseHeadSha(),
                reviewState.reviewHeadSha()
        );
    }

    private GateDiffResult buildTakeoverGateDiff(GateInstanceEntity gate, RunEntity run, String path, String reviewHeadSha) {
        String sanitizedPath = sanitizeGitPath(path);
        TakeoverReviewState reviewState = resolveTakeoverReviewState(gate, run, reviewHeadSha);
        CommandResult diffResult = runGitQuery(
                run,
                List.of(
                        "git", "diff", "--no-color", "--find-renames",
                        reviewState.baseHeadSha() + ".." + reviewState.reviewHeadSha(),
                        "--", sanitizedPath
                )
        );
        if (diffResult.exitCode() != 0) {
            throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
        }
        return new GateDiffResult(
                gate.getId(),
                run.getId(),
                sanitizedPath,
                diffResult.stdout() == null ? "" : diffResult.stdout(),
                readRevisionFileContent(run, reviewState.baseHeadSha(), sanitizedPath),
                readRevisionFileContent(run, reviewState.reviewHeadSha(), sanitizedPath)
        );
    }

    private List<GitChangeEntry> listGitRangeChanges(RunEntity run, String baseRevision, String headRevision) {
        String revisionRange = baseRevision + ".." + headRevision;
        CommandResult trackedResult = runGitQuery(
                run,
                List.of("git", "diff", "--name-status", "--find-renames", revisionRange, "--")
        );
        if (trackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read takeover git changes for run: " + run.getId());
        }
        List<TrackedChange> trackedChanges = parseTrackedChanges(trackedResult.stdout());
        CommandResult numstatResult = runGitQuery(
                run,
                List.of("git", "diff", "--numstat", "--find-renames", revisionRange, "--")
        );
        if (numstatResult.exitCode() != 0) {
            throw new ValidationException("Failed to read takeover git numstat for run: " + run.getId());
        }
        Map<String, GitNumstat> numstatByPath = parseGitNumstat(numstatResult.stdout());

        List<GitChangeEntry> result = new ArrayList<>();
        for (TrackedChange trackedChange : trackedChanges) {
            GitNumstat stat = numstatByPath.get(trackedChange.path());
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            result.add(new GitChangeEntry(trackedChange.path(), trackedChange.status(), added, removed, binary));
        }
        return result;
    }

    private String resolveExcludedAgentPrefix(RunEntity run) {
        if (run == null) {
            return null;
        }
        String flowSnapshotJson = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (flowSnapshotJson == null) {
            return null;
        }
        try {
            FlowModel flowModel = objectMapper.readValue(flowSnapshotJson, FlowModel.class);
            String codingAgent = TextUtil.normalize(TextUtil.trimToNull(flowModel.getCodingAgent()));
            if (codingAgent == null || !codingAgent.matches("[a-z0-9_-]+")) {
                return null;
            }
            return "." + codingAgent + "/";
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private boolean isAgentWorkspacePath(String path, String excludedAgentPrefix) {
        String normalizedPath = path == null ? "" : path.replace('\\', '/');
        if (normalizedPath.startsWith(excludedAgentPrefix)) {
            return true;
        }
        String prefixWithoutTrailingSlash = excludedAgentPrefix.endsWith("/")
                ? excludedAgentPrefix.substring(0, excludedAgentPrefix.length() - 1)
                : excludedAgentPrefix;
        return normalizedPath.equals(prefixWithoutTrailingSlash);
    }

    private GitNumstat readUntrackedNumstat(RunEntity run, String path) {
        CommandResult result = runGitQuery(run, List.of(
                "git", "diff", "--numstat", "--no-index", "--", "/dev/null", path
        ));
        if (result.exitCode() != 0 && result.exitCode() != 1) {
            return null;
        }
        Map<String, GitNumstat> parsed = parseGitNumstat(result.stdout());
        if (parsed.containsKey(path)) {
            return parsed.get(path);
        }
        if (!parsed.isEmpty()) {
            return parsed.values().iterator().next();
        }
        return null;
    }

    private CommandResult runGitQuery(RunEntity run, List<String> command) {
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-review");
        String suffix = String.valueOf(System.nanoTime());
        Path stdoutPath = operationRoot.resolve("git-" + suffix + ".stdout.log");
        Path stderrPath = operationRoot.resolve("git-" + suffix + ".stderr.log");
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            command,
                            resolveProjectRoot(run),
                            Math.max(10, settingsService.getAiTimeoutSeconds()),
                            stdoutPath,
                            stderrPath,
                            true
                    )
            );
            return new CommandResult(result.exitCode(), result.stdout(), result.stderr(), result.stdoutPath(), result.stderrPath());
        } catch (IOException ex) {
            throw new ValidationException("Failed to execute git command for run: " + run.getId());
        }
    }

    private String readHeadFileContent(RunEntity run, String path) {
        return readRevisionFileContent(run, "HEAD", path);
    }

    private String readRevisionFileContent(RunEntity run, String revision, String path) {
        CommandResult existsResult = runGitQuery(run, List.of("git", "cat-file", "-e", revision + ":" + path));
        if (existsResult.exitCode() != 0) {
            return "";
        }
        CommandResult showResult = runGitQuery(run, List.of("git", "show", revision + ":" + path));
        if (showResult.exitCode() != 0) {
            throw new ValidationException("Failed to read file content for path: " + path);
        }
        return showResult.stdout() == null ? "" : showResult.stdout();
    }

    private String readCurrentFileContent(RunEntity run, String path) {
        Path projectRoot = resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(path).normalize();
        if (!resolved.startsWith(projectRoot) || !workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            return "";
        }
        try {
            return workspacePort.readString(resolved, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read current file content for path: " + path);
        }
    }

    private boolean isUntrackedPath(RunEntity run, String path) {
        CommandResult result = runGitQuery(run, List.of("git", "ls-files", "--others", "--exclude-standard", "--", path));
        if (result.exitCode() != 0) {
            return false;
        }
        return parseUntrackedPaths(result.stdout()).contains(path);
    }

    private List<TrackedChange> parseTrackedChanges(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return List.of();
        }
        List<TrackedChange> changes = new ArrayList<>();
        for (String line : rawStatus.split("\n")) {
            String value = TextUtil.trimToNull(line);
            if (value == null) {
                continue;
            }
            String[] parts = value.split("\t");
            if (parts.length < 2) {
                continue;
            }
            String statusCode = parts[0].trim();
            String path;
            if (statusCode.startsWith("R") && parts.length >= 3) {
                path = parts[2].trim();
            } else {
                path = parts[1].trim();
            }
            if (path.isBlank()) {
                continue;
            }
            changes.add(new TrackedChange(path.replace('\\', '/'), mapTrackedStatus(statusCode)));
        }
        return changes;
    }

    private String mapTrackedStatus(String statusCode) {
        if (statusCode == null || statusCode.isBlank()) {
            return "modified";
        }
        String normalized = statusCode.toUpperCase(Locale.ROOT);
        if (normalized.startsWith("R")) {
            return "renamed";
        }
        if (normalized.startsWith("A")) {
            return "added";
        }
        if (normalized.startsWith("D")) {
            return "deleted";
        }
        if (normalized.startsWith("M")) {
            return "modified";
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    private List<String> parseUntrackedPaths(String rawPaths) {
        if (rawPaths == null || rawPaths.isBlank()) {
            return List.of();
        }
        return Arrays.stream(rawPaths.split("\n"))
                .map(TextUtil::trimToNull)
                .filter(Objects::nonNull)
                .map((value) -> value.replace('\\', '/'))
                .distinct()
                .toList();
    }

    private Map<String, GitNumstat> parseGitNumstat(String rawNumstat) {
        Map<String, GitNumstat> stats = new LinkedHashMap<>();
        if (rawNumstat == null || rawNumstat.isBlank()) {
            return stats;
        }
        for (String line : rawNumstat.split("\n")) {
            if (line == null || line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 3) {
                continue;
            }
            String addedRaw = parts[0].trim();
            String removedRaw = parts[1].trim();
            String path = normalizeNumstatPath(parts[2].trim());
            boolean binary = "-".equals(addedRaw) || "-".equals(removedRaw);
            int added = binary ? 0 : parseIntSafe(addedRaw);
            int removed = binary ? 0 : parseIntSafe(removedRaw);
            stats.put(path, new GitNumstat(added, removed, binary));
        }
        return stats;
    }

    private String normalizeNumstatPath(String rawPath) {
        String path = rawPath == null ? "" : rawPath.trim();
        if (path.contains(" => ")) {
            String[] parts = path.split(" => ");
            path = parts[parts.length - 1].trim();
        }
        if (path.startsWith("b/")) {
            path = path.substring(2);
        }
        return path;
    }

    private int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private String sanitizeGitPath(String path) {
        String value = TextUtil.trimToNull(path);
        if (value == null) {
            throw new ValidationException("path is required");
        }
        if (Path.of(value).isAbsolute()) {
            throw new ValidationException("absolute path is forbidden");
        }
        Path normalized = Path.of(value).normalize();
        if (normalized.startsWith("..")) {
            throw new ValidationException("path escapes repository root");
        }
        return normalized.toString().replace('\\', '/');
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
            if (branch == null || baseHeadSha == null) {
                throw new ValidationException("Takeover payload is incomplete");
            }
            return new TakeoverMetadata(branch, baseHeadSha, remoteName == null ? "origin" : remoteName);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Takeover payload is invalid");
        }
    }

    private record GitNumstat(
            int added,
            int removed,
            boolean binary
    ) {}

    private record TrackedChange(
            String path,
            String status
    ) {}

    private record TakeoverMetadata(
            String branch,
            String baseHeadSha,
            String remoteName
    ) {}

    private record TakeoverReviewState(
            String baseHeadSha,
            String reviewHeadSha
    ) {}
}
