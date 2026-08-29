package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RepositoryChangesResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class GitReviewService {
    private static final long MAX_RUN_SCOPE_GATE_FILE_BYTES = 512_000L;
    private static final int BINARY_PROBE_BYTES = 8000;
    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TEAM_MEMBER.name());
    private static final Pattern FULL_OBJECT_ID_PATTERN = Pattern.compile("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})");

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunBranchSyncService runBranchSyncService;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final RunGitReviewCore gitReviewCore;
    private final WorkspacePort workspacePort;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final ProjectWorkspacePathResolver projectWorkspacePathResolver;
    private final RunScopeSnapshotService runScopeSnapshotService;

    public GitReviewService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RunGitReviewCore gitReviewCore,
            WorkspacePort workspacePort,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort,
                runRepositoryWorkspaceService,
                null
        );
    }

    @Autowired
    public GitReviewService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RunGitReviewCore gitReviewCore,
            WorkspacePort workspacePort,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunScopeSnapshotService runScopeSnapshotService
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runBranchSyncService = runBranchSyncService;
        this.artifactVersionRepository = artifactVersionRepository;
        this.gitReviewCore = gitReviewCore;
        this.workspacePort = workspacePort;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.projectWorkspacePathResolver = new ProjectWorkspacePathResolver(runWorkspacePaths, runRepositoryWorkspaceService);
        this.runScopeSnapshotService = runScopeSnapshotService;
    }

    public GitReviewService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunBranchSyncService runBranchSyncService,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RunGitReviewCore gitReviewCore,
            WorkspacePort workspacePort
    ) {
        this(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort,
                null,
                null
        );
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
        Optional<GateReviewMetadata> reviewMetadata = returnedGateReviewMetadata(gate, run);
        if (reviewMetadata.isPresent()) {
            return collectReturnedTakeoverGateChanges(gate, run, reviewMetadata.get());
        }
        List<RepositoryChangesResult> repositories = collectRepositoryChanges(
                run,
                new RunGitReviewCore.WorkingTreeBase("HEAD")
        );
        repositories = excludeGateAskRuntimePaths(repositories);
        List<GitChangeEntry> changes = flattenRepositoryChanges(repositories);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            changes = excludeCurrentHumanInputEditableArtifacts(gate, changes);
            repositories = RepositoryChangesResult.groupByRepository(changes);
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
                repositories,
                extractRunScopeChanges(gate.getPayloadJson()),
                changes.size(),
                added,
                removed,
                focusFilePath,
                null,
                null
        );
    }

    private GateChangesResult collectReturnedTakeoverGateChanges(
            GateInstanceEntity gate,
            RunEntity run,
            GateReviewMetadata metadata
    ) {
        List<RepositoryChangesResult> repositories = collectRepositoryChanges(
                run,
                repository -> new RunGitReviewCore.WorkingTreeBase(
                        reviewBaseHeadSha(metadata, repository))
        );
        repositories = excludeGateAskRuntimePaths(repositories);
        repositories = excludeRunScopeGitChanges(repositories);
        List<GitChangeEntry> changes = flattenRepositoryChanges(repositories);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            changes = excludeCurrentHumanInputEditableArtifacts(gate, changes);
            repositories = RepositoryChangesResult.groupByRepository(changes);
        }
        String statusLabel = gate.getGateKind() == GateKind.HUMAN_INPUT ? "Awaiting input" : "Ready for review";
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        List<RunScopeChangeEntry> runScopeChanges = cumulativeReturnedRunScopeChanges(gate, run);
        String focusFilePath = resolveFocusFilePath(gate, run, changes);
        if (focusFilePath == null && !runScopeChanges.isEmpty()) {
            RunScopeChangeEntry focus = runScopeChanges.stream()
                    .filter(entry -> !"deleted".equalsIgnoreCase(entry.status()))
                    .findFirst()
                    .orElse(runScopeChanges.getFirst());
            focusFilePath = toRunScopeReviewPath(focus.path());
        }
        String primaryReviewBaseHeadSha = reviewBaseHeadSha(
                metadata,
                repositoriesForRun(run).getFirst()
        );
        return new GateChangesResult(
                gate.getId(),
                run.getId(),
                gate.getGateKind().name().toLowerCase(Locale.ROOT),
                gate.getStatus().name().toLowerCase(Locale.ROOT),
                statusLabel,
                changes,
                repositories,
                runScopeChanges,
                changes.size() + runScopeChanges.size(),
                added,
                removed,
                focusFilePath,
                primaryReviewBaseHeadSha,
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

    private List<RunScopeChangeEntry> extractRunScopeChanges(String payloadJson) {
        String normalizedPayload = TextUtil.trimToNull(payloadJson);
        if (normalizedPayload == null) {
            return List.of();
        }
        try {
            JsonNode payload = objectMapper.readTree(normalizedPayload);
            JsonNode items = payload.get("run_scope_changes");
            if (items == null || !items.isArray() || items.isEmpty()) {
                return List.of();
            }
            Map<String, RunScopeChangeEntry> result = new LinkedHashMap<>();
            for (JsonNode item : items) {
                String path = TextUtil.trimToNull(item.path("path").asText(null));
                Optional<String> canonicalPath = canonicalRunScopePath(path);
                if (canonicalPath.isEmpty()) {
                    continue;
                }
                result.put(canonicalPath.get(), new RunScopeChangeEntry(
                        canonicalPath.get(),
                        TextUtil.trimToNull(item.path("status").asText(null)),
                        item.path("size_bytes").asLong(0L),
                        TextUtil.trimToNull(item.path("checksum").asText(null))
                ));
            }
            return List.copyOf(result.values());
        } catch (Exception ex) {
            return List.of();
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
        if (isRunScopeReviewPath(path)) {
            return buildRunScopeGateFile(gate, run, path);
        }
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            return buildTakeoverGateDiff(gate, run, path, reviewHeadSha);
        }
        Optional<GateReviewMetadata> reviewMetadata = returnedGateReviewMetadata(gate, run);
        if (reviewMetadata.isPresent()) {
            RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
            RunGitReviewCore.FileDiff fileDiff = gitReviewCore.buildFileDiff(
                    run,
                    repositoryPath.repository(),
                    new RunGitReviewCore.WorkingTreeBase(reviewBaseHeadSha(
                            reviewMetadata.get(),
                            repositoryPath.repository()
                    )),
                    repositoryPath.repoRelativePath()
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
        RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
        RunGitReviewCore.FileDiff fileDiff = gitReviewCore.buildFileDiff(
                run,
                repositoryPath.repository(),
                new RunGitReviewCore.WorkingTreeBase("HEAD"),
                repositoryPath.repoRelativePath()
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

    private boolean isRunScopeReviewPath(String path) {
        String normalized = TextUtil.trimToNull(path);
        return normalized != null && normalized.replace('\\', '/').startsWith(".hgsdlc/");
    }

    private GateDiffResult buildRunScopeGateFile(GateInstanceEntity gate, RunEntity run, String path) {
        String relative = canonicalRunScopePath(path)
                .orElseThrow(() -> new ValidationException("Invalid run-scope path"));
        RunScopeChangeEntry reviewEntry = applicableRunScopeReviewEntries(gate, run).stream()
                .filter(Objects::nonNull)
                .filter(entry -> relative.equals(canonicalRunScopePath(entry.path()).orElse(null)))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("File not found: " + path));
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runRoot).toAbsolutePath().normalize();
        Path resolved = runScopeRoot.resolve(relative).normalize();
        if (!resolved.startsWith(runScopeRoot)) {
            throw new ValidationException("path escapes run scope root");
        }
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            if ("deleted".equalsIgnoreCase(TextUtil.trimToNull(reviewEntry.status()))) {
                return new GateDiffResult(gate.getId(), run.getId(), path, "", "", "", false, false, true);
            }
            throw new NotFoundException("File not found: " + path);
        }
        try {
            Path trustedRunRoot = runRoot.toAbsolutePath().normalize();
            if (!runScopeRoot.startsWith(trustedRunRoot)) {
                throw new ValidationException("path escapes run scope root");
            }
            SecureRunScopeFile file = readRunScopeFileSecurely(trustedRunRoot, resolved);
            if (file.size() > MAX_RUN_SCOPE_GATE_FILE_BYTES) {
                return new GateDiffResult(gate.getId(), run.getId(), path, "", "", "", false, true);
            }
            if (isBinary(file.content())) {
                return new GateDiffResult(gate.getId(), run.getId(), path, "", "", "", true, false);
            }
            return new GateDiffResult(
                    gate.getId(),
                    run.getId(),
                    path,
                    "",
                    "",
                    new String(file.content(), StandardCharsets.UTF_8)
            );
        } catch (IOException ex) {
            throw new ValidationException("Failed to read run-scope file: " + path);
        }
    }

    private List<RunScopeChangeEntry> applicableRunScopeReviewEntries(GateInstanceEntity gate, RunEntity run) {
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            return currentRunScopeChanges(gate, run);
        }
        if (hasCompletedTakeoverRunScopePayload(gate.getPayloadJson())) {
            return cumulativeReturnedRunScopeChanges(gate, run);
        }
        return extractRunScopeChanges(gate.getPayloadJson());
    }

    private boolean hasCompletedTakeoverRunScopePayload(String payloadJson) {
        String normalizedPayload = TextUtil.trimToNull(payloadJson);
        if (normalizedPayload == null) {
            return false;
        }
        try {
            JsonNode payload = objectMapper.readTree(normalizedPayload);
            return payload != null
                    && payload.isObject()
                    && payload.has("takeover_completed_at")
                    && payload.has("takeover_run_scope_baseline");
        } catch (JsonProcessingException ex) {
            return false;
        }
    }

    private byte[] readRunScopeContent(SeekableByteChannel channel, long size) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate((int) size);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                break;
            }
        }
        return Arrays.copyOf(buffer.array(), buffer.position());
    }

    private SecureRunScopeFile readRunScopeFileSecurely(Path trustedRunRoot, Path resolved) throws IOException {
        Path relative = trustedRunRoot.relativize(resolved);
        if (relative.getNameCount() == 0 || relative.startsWith("..")) {
            throw new ValidationException("path escapes run scope root");
        }
        try (var rootStream = Files.newDirectoryStream(trustedRunRoot)) {
            if (!(rootStream instanceof SecureDirectoryStream<?>)) {
                throw new ValidationException("Secure run-scope file access is unavailable");
            }
            @SuppressWarnings("unchecked")
            SecureDirectoryStream<Path> secureRoot = (SecureDirectoryStream<Path>) rootStream;
            return readRunScopeFileSecurely(secureRoot, relative, 0);
        }
    }

    private SecureRunScopeFile readRunScopeFileSecurely(
            SecureDirectoryStream<Path> directory,
            Path relative,
            int segmentIndex
    ) throws IOException {
        Path segment = relative.getName(segmentIndex);
        if (segmentIndex < relative.getNameCount() - 1) {
            try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(
                    segment,
                    LinkOption.NOFOLLOW_LINKS
            )) {
                return readRunScopeFileSecurely(child, relative, segmentIndex + 1);
            }
        }
        try (SeekableByteChannel channel = directory.newByteChannel(
                segment,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        )) {
            long size = channel.size();
            byte[] content = size > MAX_RUN_SCOPE_GATE_FILE_BYTES
                    ? new byte[0]
                    : readRunScopeContent(channel, size);
            return new SecureRunScopeFile(size, content);
        }
    }

    private boolean isBinary(byte[] content) {
        int probe = Math.min(content.length, BINARY_PROBE_BYTES);
        for (int i = 0; i < probe; i++) {
            if (content[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /** Working-tree changes against HEAD; used by gate review and gate payload building. */
    public List<GitChangeEntry> listGitChanges(RunEntity run) {
        return flattenRepositoryChanges(collectRepositoryChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD")));
    }

    public Map<String, String> captureReviewBaseHeadShas(RunEntity run) {
        Map<String, String> result = new LinkedHashMap<>();
        for (RunRepositoryWorkspace repository : repositoriesForRun(run)) {
            result.put(repository.alias(), runBranchSyncService.resolveHead(run, repository));
        }
        return result;
    }

    public String primaryRepositoryAlias(RunEntity run) {
        return repositoriesForRun(run).getFirst().alias();
    }

    private List<RepositoryChangesResult> collectRepositoryChanges(RunEntity run, RunGitReviewCore.DiffBase base) {
        return collectRepositoryChanges(run, ignored -> base);
    }

    private List<RepositoryChangesResult> collectRepositoryChanges(
            RunEntity run,
            Function<RunRepositoryWorkspace, RunGitReviewCore.DiffBase> baseResolver
    ) {
        return repositoriesForRun(run).stream()
                .map(repository -> RepositoryChangesResult.from(
                        repository.alias(),
                        gitReviewCore.listChanges(run, repository, baseResolver.apply(repository))
                ))
                .toList();
    }

    private List<GitChangeEntry> flattenRepositoryChanges(List<RepositoryChangesResult> repositories) {
        return repositories.stream()
                .flatMap(repository -> repository.changes().stream())
                .toList();
    }

    private List<RepositoryChangesResult> excludeGateAskRuntimePaths(List<RepositoryChangesResult> repositories) {
        return repositories.stream()
                .map(repository -> RepositoryChangesResult.from(
                        repository.alias(),
                        repository.changes().stream()
                                .filter(change -> !isGateAskRuntimeChange(change))
                                .toList()
                ))
                .filter(repository -> !repository.changes().isEmpty())
                .toList();
    }

    private boolean isGateAskRuntimeChange(GitChangeEntry change) {
        return isGateAskRuntimePath(change.path()) || isGateAskRuntimePath(change.workspacePath());
    }

    private boolean isGateAskRuntimePath(String path) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return false;
        }
        String comparable = normalized.replace('\\', '/').replaceFirst("^\\./+", "");
        return comparable.startsWith(".hgsdlc/ask/")
                || comparable.equals(".hgsdlc/ask")
                || comparable.contains("/.hgsdlc/ask/");
    }

    private List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return runRepositoryWorkspaceService.repositoriesForRun(run);
        }
        return List.of(new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                run.getBaseHeadSha()
        ));
    }

    private RepositoryPath resolveRepositoryPath(RunEntity run, String path) {
        ProjectWorkspacePathResolution resolution;
        try {
            resolution = projectWorkspacePathResolver.resolveProjectPath(run, path);
        } catch (RunStepService.NodeFailureException ex) {
            throw new ValidationException(ex.getMessage());
        }
        RunRepositoryWorkspace repository = repositoriesForRun(run).stream()
                .filter(candidate -> candidate.alias().equals(resolution.repoSlug()))
                .findFirst()
                .orElseGet(() -> new RunRepositoryWorkspace(
                        run.getId(),
                        resolution.repoSlug(),
                        resolution.repoRoot(),
                        null,
                        run.getTargetBranch(),
                        run.getWorkBranch(),
                        run.getBaseHeadSha()
                ));
        return new RepositoryPath(repository, resolution.repoRelativePath());
    }

    private GateChangesResult collectTakeoverGateChanges(GateInstanceEntity gate, RunEntity run) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        if (metadata.localMode()) {
            List<RepositoryChangesResult> repositories = collectRepositoryChanges(
                    run,
                    repository -> new RunGitReviewCore.WorkingTreeBase(
                            takeoverBaseHeadSha(metadata, repository, defaultRepositoryAlias(run)))
            );
            return buildTakeoverChangesResult(
                    gate, run, repositories, currentRunScopeChanges(gate, run),
                    metadata.baseHeadSha(), null, "Review local takeover changes");
        }
        Map<String, TakeoverReviewState> reviewStates = fetchTakeoverReviewStates(run, metadata);
        TakeoverReviewState primaryReviewState = primaryReviewState(run, metadata, reviewStates);
        List<RepositoryChangesResult> repositories = collectRepositoryChanges(
                run,
                repository -> {
                    TakeoverReviewState reviewState = reviewStates.get(repository.alias());
                    if (reviewState == null) {
                        reviewState = new TakeoverReviewState(
                                takeoverBaseHeadSha(metadata, repository, defaultRepositoryAlias(run)),
                                "HEAD"
                        );
                    }
                    return new RunGitReviewCore.RangeBase(reviewState.baseHeadSha(), reviewState.reviewHeadSha());
                }
        );
        return buildTakeoverChangesResult(
                gate, run, repositories, currentRunScopeChanges(gate, run),
                primaryReviewState.baseHeadSha(), primaryReviewState.reviewHeadSha(), "Review human changes");
    }

    private GateChangesResult buildTakeoverChangesResult(
            GateInstanceEntity gate,
            RunEntity run,
            List<RepositoryChangesResult> repositories,
            List<RunScopeChangeEntry> runScopeChanges,
            String baseHeadSha,
            String reviewHeadSha,
            String nonEmptyStatusLabel
    ) {
        List<RepositoryChangesResult> gitRepositories = excludeRunScopeGitChanges(repositories);
        List<GitChangeEntry> changes = flattenRepositoryChanges(gitRepositories);
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        String gitFocusFilePath = changes.stream()
                .filter((c) -> "modified".equals(c.status()) && !c.binary())
                .map(GitChangeEntry::path)
                .findFirst()
                .orElse(changes.isEmpty() ? null : changes.get(0).path());
        String runScopeFocusFilePath = runScopeChanges.stream()
                .map(RunScopeChangeEntry::path)
                .map(GitReviewService::toRunScopeReviewPath)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        String focusFilePath = gitFocusFilePath == null ? runScopeFocusFilePath : gitFocusFilePath;
        boolean hasChanges = !changes.isEmpty() || !runScopeChanges.isEmpty();
        String statusLabel = hasChanges ? nonEmptyStatusLabel : "Diff is empty for now";
        return new GateChangesResult(
                gate.getId(),
                run.getId(),
                gate.getGateKind().name().toLowerCase(Locale.ROOT),
                gate.getStatus().name().toLowerCase(Locale.ROOT),
                statusLabel,
                changes,
                gitRepositories,
                runScopeChanges,
                changes.size() + runScopeChanges.size(),
                added,
                removed,
                focusFilePath,
                baseHeadSha,
                reviewHeadSha
        );
    }

    private List<RepositoryChangesResult> excludeRunScopeGitChanges(List<RepositoryChangesResult> repositories) {
        return repositories.stream()
                .map(repository -> RepositoryChangesResult.from(
                        repository.alias(),
                        repository.changes().stream()
                                .filter(change -> !isRunScopeGitChange(change))
                                .toList()
                ))
                .filter(repository -> !repository.changes().isEmpty())
                .toList();
    }

    private boolean isRunScopeGitChange(GitChangeEntry change) {
        return isRunScopeGitChangePath(change.path()) || isRunScopeGitChangePath(change.workspacePath());
    }

    private boolean isRunScopeGitChangePath(String path) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return false;
        }
        String comparable = normalized.replace('\\', '/').replaceFirst("^\\./+", "");
        return comparable.startsWith(".hgsdlc/") || comparable.contains("/.hgsdlc/");
    }

    private static String toRunScopeReviewPath(String path) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return null;
        }
        return normalized.startsWith(".hgsdlc/") ? normalized : ".hgsdlc/" + normalized;
    }

    private List<RunScopeChangeEntry> currentRunScopeChanges(GateInstanceEntity gate, RunEntity run) {
        if (runScopeSnapshotService == null) {
            return List.of();
        }
        return currentRunScopeChanges(gate, canonicalCurrentRunScopeChanges(run));
    }

    private List<RunScopeChangeEntry> currentRunScopeChanges(
            GateInstanceEntity gate,
            Map<String, RunScopeChangeEntry> currentByPath
    ) {
        Optional<Map<String, RunScopeChangeEntry>> baseline = extractTakeoverRunScopeBaseline(gate.getPayloadJson());
        if (baseline.isEmpty()) {
            return List.copyOf(currentByPath.values());
        }
        return diffRunScopeChanges(baseline.get(), currentByPath);
    }

    private List<RunScopeChangeEntry> cumulativeReturnedRunScopeChanges(GateInstanceEntity gate, RunEntity run) {
        JsonNode payload = readReturnedRunScopePayload(gate.getPayloadJson());
        Map<String, RunScopeChangeEntry> gateOpenByPath = strictReturnedRunScopeEntries(
                payload,
                "run_scope_changes",
                "Returned gate run-scope changes are invalid"
        ).orElseGet(LinkedHashMap::new);
        Optional<Map<String, RunScopeChangeEntry>> takeoverBaseline = strictReturnedRunScopeEntries(
                payload,
                "takeover_run_scope_baseline",
                "Takeover run-scope baseline is invalid"
        );
        if (runScopeSnapshotService == null) {
            return gateOpenByPath.keySet().stream()
                    .map(path -> new RunScopeChangeEntry(path, "deleted", 0L, null))
                    .sorted(Comparator.comparing(RunScopeChangeEntry::path))
                    .toList();
        }
        Map<String, RunScopeChangeEntry> currentByPath = canonicalCurrentRunScopeChanges(run);
        Set<String> selectedPaths = new LinkedHashSet<>();
        if (takeoverBaseline.isPresent()) {
            selectedPaths.addAll(gateOpenByPath.keySet());
            diffRunScopeChanges(takeoverBaseline.get(), currentByPath)
                    .forEach(entry -> selectedPaths.add(entry.path()));
        } else {
            // Legacy returned gates have no full takeover snapshot. Materialize every gate-open path, but do not add
            // current paths unknown to that payload because they may be older historical artifacts.
            selectedPaths.addAll(gateOpenByPath.keySet());
        }

        // UI contract: existing rows open current contents. Deleted rows are no-content placeholders and the UI must
        // treat them as deleted; historical contents are not stored, so no historical line diff is implied.
        return selectedPaths.stream()
                .map(path -> currentByPath.getOrDefault(
                        path,
                        new RunScopeChangeEntry(path, "deleted", 0L, null)
                ))
                .sorted(Comparator.comparing(RunScopeChangeEntry::path))
                .toList();
    }

    private Map<String, RunScopeChangeEntry> canonicalCurrentRunScopeChanges(RunEntity run) {
        Map<String, RunScopeChangeEntry> currentByPath = new LinkedHashMap<>();
        for (RunScopeChangeEntry entry : runScopeSnapshotService.listRunScopeChanges(run)) {
            if (entry == null) {
                continue;
            }
            Optional<String> canonicalPathCandidate = canonicalRunScopePath(entry.path());
            if (canonicalPathCandidate.isEmpty()) {
                continue;
            }
            String canonicalPath = canonicalPathCandidate.get();
            currentByPath.put(canonicalPath, new RunScopeChangeEntry(
                    canonicalPath,
                    entry.status(),
                    entry.sizeBytes(),
                    entry.checksum()
            ));
        }
        return currentByPath;
    }

    private JsonNode readReturnedRunScopePayload(String payloadJson) {
        try {
            JsonNode payload = objectMapper.readTree(payloadJson);
            if (payload == null || !payload.isObject()) {
                throw new ValidationException("Returned gate run-scope payload is invalid");
            }
            return payload;
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Returned gate run-scope payload is invalid");
        }
    }

    private Optional<Map<String, RunScopeChangeEntry>> strictReturnedRunScopeEntries(
            JsonNode payload,
            String fieldName,
            String errorMessage
    ) {
        JsonNode items = payload.get(fieldName);
        if (items == null) {
            return Optional.empty();
        }
        if (!items.isArray()) {
            throw new ValidationException(errorMessage);
        }
        Map<String, RunScopeChangeEntry> result = new LinkedHashMap<>();
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) {
                throw new ValidationException(errorMessage);
            }
            JsonNode pathNode = item.get("path");
            Optional<String> canonicalPath = pathNode != null && pathNode.isTextual()
                    ? canonicalRunScopePath(pathNode.textValue())
                    : Optional.empty();
            JsonNode statusNode = item.get("status");
            JsonNode sizeNode = item.get("size_bytes");
            JsonNode checksumNode = item.get("checksum");
            boolean invalidStatus = statusNode != null
                    && (!statusNode.isTextual() || TextUtil.trimToNull(statusNode.textValue()) == null);
            boolean invalidSize = sizeNode != null
                    && (!sizeNode.isIntegralNumber() || !sizeNode.canConvertToLong() || sizeNode.asLong() < 0L);
            if (canonicalPath.isEmpty()
                    || invalidStatus
                    || invalidSize
                    || (checksumNode != null && !checksumNode.isNull() && !checksumNode.isTextual())) {
                throw new ValidationException(errorMessage);
            }
            result.put(canonicalPath.get(), new RunScopeChangeEntry(
                    canonicalPath.get(),
                    statusNode == null ? null : TextUtil.trimToNull(statusNode.textValue()),
                    sizeNode == null ? 0L : sizeNode.asLong(),
                    checksumNode == null || checksumNode.isNull()
                            ? null
                            : TextUtil.trimToNull(checksumNode.textValue())
            ));
        }
        return Optional.of(result);
    }

    private Optional<Map<String, RunScopeChangeEntry>> extractTakeoverRunScopeBaseline(String payloadJson) {
        Optional<Map<String, RunScopeChangeEntry>> explicitBaseline = extractRunScopeChangeMap(
                payloadJson,
                "takeover_run_scope_baseline"
        );
        if (explicitBaseline.isPresent()) {
            return explicitBaseline;
        }
        return extractRunScopeChangeMap(payloadJson, "run_scope_changes");
    }

    private Optional<Map<String, RunScopeChangeEntry>> extractRunScopeChangeMap(String payloadJson, String fieldName) {
        String normalizedPayload = TextUtil.trimToNull(payloadJson);
        if (normalizedPayload == null) {
            return Optional.empty();
        }
        try {
            JsonNode payload = objectMapper.readTree(normalizedPayload);
            JsonNode items = payload.get(fieldName);
            if (items == null || !items.isArray()) {
                return Optional.empty();
            }
            Map<String, RunScopeChangeEntry> result = new LinkedHashMap<>();
            for (JsonNode item : items) {
                String path = TextUtil.trimToNull(item.path("path").asText(null));
                Optional<String> canonicalPath = canonicalRunScopePath(path);
                if (canonicalPath.isEmpty()) {
                    continue;
                }
                result.put(canonicalPath.get(), new RunScopeChangeEntry(
                        canonicalPath.get(),
                        TextUtil.trimToNull(item.path("status").asText(null)),
                        item.path("size_bytes").asLong(0L),
                        TextUtil.trimToNull(item.path("checksum").asText(null))
                ));
            }
            return Optional.of(result);
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private List<RunScopeChangeEntry> diffRunScopeChanges(
            Map<String, RunScopeChangeEntry> baselineByPath,
            Map<String, RunScopeChangeEntry> currentByPath
    ) {
        List<RunScopeChangeEntry> result = new ArrayList<>();
        for (Map.Entry<String, RunScopeChangeEntry> entry : currentByPath.entrySet()) {
            RunScopeChangeEntry previous = baselineByPath.get(entry.getKey());
            RunScopeChangeEntry currentEntry = entry.getValue();
            if (previous == null || !sameRunScopeFile(previous, currentEntry)) {
                result.add(new RunScopeChangeEntry(
                        entry.getKey(),
                        currentEntry.status(),
                        currentEntry.sizeBytes(),
                        currentEntry.checksum()
                ));
            }
        }
        for (Map.Entry<String, RunScopeChangeEntry> entry : baselineByPath.entrySet()) {
            if (!currentByPath.containsKey(entry.getKey())) {
                result.add(new RunScopeChangeEntry(entry.getKey(), "deleted", 0L, null));
            }
        }
        result.sort(Comparator.comparing(RunScopeChangeEntry::path));
        return result;
    }

    private boolean sameRunScopeFile(RunScopeChangeEntry baseline, RunScopeChangeEntry current) {
        return Objects.equals(TextUtil.trimToNull(baseline.status()), TextUtil.trimToNull(current.status()))
                && baseline.sizeBytes() == current.sizeBytes()
                && WorkspaceFs.runScopeChecksumsMatch(
                        TextUtil.trimToNull(baseline.checksum()),
                        TextUtil.trimToNull(current.checksum())
                );
    }

    private static Optional<String> canonicalRunScopePath(String path) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return Optional.empty();
        }
        String comparable = normalized.replace('\\', '/');
        boolean windowsAbsolute = comparable.length() >= 3
                && Character.isLetter(comparable.charAt(0))
                && comparable.charAt(1) == ':'
                && comparable.charAt(2) == '/';
        if (comparable.indexOf('\0') >= 0 || comparable.startsWith("/") || windowsAbsolute) {
            return Optional.empty();
        }
        if (comparable.startsWith(".hgsdlc/")) {
            comparable = comparable.substring(".hgsdlc/".length());
        }
        if (comparable.isEmpty() || ".hgsdlc".equals(comparable) || comparable.startsWith(".hgsdlc/")) {
            return Optional.empty();
        }
        for (String segment : comparable.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return Optional.empty();
            }
        }
        return Optional.of(comparable);
    }

    private GateDiffResult buildTakeoverGateDiff(GateInstanceEntity gate, RunEntity run, String path, String reviewHeadSha) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        RunGitReviewCore.FileDiff fileDiff;
        if (metadata.localMode()) {
            RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
            fileDiff = gitReviewCore.buildFileDiff(
                    run,
                    repositoryPath.repository(),
                    new RunGitReviewCore.WorkingTreeBase(
                            takeoverBaseHeadSha(metadata, repositoryPath.repository(), defaultRepositoryAlias(run))),
                    repositoryPath.repoRelativePath()
            );
        } else {
            RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
            TakeoverReviewState reviewState = resolveTakeoverReviewState(
                    gate,
                    run,
                    repositoryPath.repository(),
                    reviewHeadSha
            );
            fileDiff = gitReviewCore.buildFileDiff(
                    run,
                    repositoryPath.repository(),
                    new RunGitReviewCore.RangeBase(reviewState.baseHeadSha(), reviewState.reviewHeadSha()),
                    repositoryPath.repoRelativePath()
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

    private Map<String, TakeoverReviewState> fetchTakeoverReviewStates(RunEntity run, TakeoverMetadata metadata) {
        Map<String, TakeoverReviewState> states = new LinkedHashMap<>();
        List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
        String defaultRepositoryAlias = repositories.getFirst().alias();
        for (RunRepositoryWorkspace repository : repositories) {
            String branchName = repository.alias().equals(defaultRepositoryAlias)
                    ? metadata.branch()
                    : takeoverBranchName(metadata, repository);
            String headSha = runBranchSyncService.fetchBranch(run, repository, metadata.remoteName(), branchName);
            states.put(repository.alias(), new TakeoverReviewState(
                    takeoverBaseHeadSha(metadata, repository, defaultRepositoryAlias),
                    headSha
            ));
        }
        return states;
    }

    private TakeoverReviewState primaryReviewState(
            RunEntity run,
            TakeoverMetadata metadata,
            Map<String, TakeoverReviewState> reviewStates
    ) {
        String defaultRepositoryAlias = defaultRepositoryAlias(run);
        TakeoverReviewState defaultReviewState = reviewStates.get(defaultRepositoryAlias);
        return Optional.ofNullable(defaultReviewState)
                .orElseGet(() -> new TakeoverReviewState(metadata.baseHeadSha(), "HEAD"));
    }

    private TakeoverReviewState resolveTakeoverReviewState(
            GateInstanceEntity gate,
            RunEntity run,
            RunRepositoryWorkspace repository,
            String reviewHeadSha
    ) {
        TakeoverMetadata metadata = parseTakeoverMetadata(gate);
        String defaultRepositoryAlias = defaultRepositoryAlias(run);
        String submittedReviewHeadSha = repository.alias().equals(defaultRepositoryAlias)
                ? TextUtil.trimToNull(reviewHeadSha)
                : null;
        String branchName = repository.alias().equals(defaultRepositoryAlias)
                ? metadata.branch()
                : takeoverBranchName(metadata, repository);
        String fetchedReviewHeadSha = TextUtil.trimToNull(
                runBranchSyncService.fetchBranch(run, repository, metadata.remoteName(), branchName)
        );
        if (!isFullObjectId(fetchedReviewHeadSha)) {
            throw new ValidationException("Fetched takeover branch head is invalid");
        }
        if (submittedReviewHeadSha != null && !isFullObjectId(submittedReviewHeadSha)) {
            throw new ValidationException("review_head_sha must be a full object ID");
        }
        if (submittedReviewHeadSha != null && !submittedReviewHeadSha.equalsIgnoreCase(fetchedReviewHeadSha)) {
            throw new ConflictException("review_head_sha does not match the current takeover branch head");
        }
        return new TakeoverReviewState(
                takeoverBaseHeadSha(metadata, repository, defaultRepositoryAlias),
                fetchedReviewHeadSha
        );
    }

    private String takeoverBaseHeadSha(
            TakeoverMetadata metadata,
            RunRepositoryWorkspace repository,
            String defaultRepositoryAlias
    ) {
        String mappedBase = metadata.repositoryBaseHeadShas().get(repository.alias());
        if (mappedBase != null) {
            return mappedBase;
        }
        if (repository.alias().equals(defaultRepositoryAlias)) {
            return metadata.baseHeadSha();
        }
        throw new ValidationException("Takeover base SHA is missing for repository " + repository.alias());
    }

    private String defaultRepositoryAlias(RunEntity run) {
        return repositoriesForRun(run).getFirst().alias();
    }

    private String takeoverBranchName(TakeoverMetadata metadata, RunRepositoryWorkspace repository) {
        String repositoryBranch = TextUtil.trimToNull(repository.workBranch());
        return repositoryBranch == null ? metadata.branch() : repositoryBranch;
    }

    private Optional<GateReviewMetadata> returnedGateReviewMetadata(GateInstanceEntity gate, RunEntity run) {
        if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
            return Optional.empty();
        }
        Optional<JsonNode> candidatePayload = returnedGateCandidatePayload(gate);
        if (candidatePayload.isEmpty()) {
            return Optional.empty();
        }
        GateReviewMetadata metadata = parseGateReviewMetadata(candidatePayload.get());
        if (!metadata.takeoverCompleted()) {
            throw new ValidationException("Takeover completion timestamp is invalid");
        }
        if (!metadata.reviewBaseHeadShasValid()) {
            throw new ValidationException("Review baseline map is invalid");
        }
        if (metadata.completionModePresent() && !metadata.completionModeValid()) {
            throw new ValidationException("Takeover completion mode is invalid");
        }
        if (metadata.primaryReviewBaseHeadShaPresent() && !metadata.primaryReviewBaseHeadShaValid()) {
            throw new ValidationException("Primary review baseline is invalid");
        }

        List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
        if (repositories.isEmpty()) {
            throw new ValidationException("Run has no repository workspaces");
        }
        RunRepositoryWorkspace primaryRepository = repositories.getFirst();
        String primaryMapReviewBaseHeadSha = metadata.reviewBaseHeadShas().get(primaryRepository.alias());
        if (metadata.primaryReviewBaseHeadSha() != null
                && primaryMapReviewBaseHeadSha != null
                && !metadata.primaryReviewBaseHeadSha().equalsIgnoreCase(primaryMapReviewBaseHeadSha)) {
            throw new ValidationException("Primary review baseline conflicts with repository baseline");
        }
        for (RunRepositoryWorkspace repository : repositories) {
            String reviewBaseHeadSha = metadata.reviewBaseHeadShas().get(repository.alias());
            if (reviewBaseHeadSha == null) {
                throw new ValidationException("Review baseline is missing for repository " + repository.alias());
            }
            if (!runBranchSyncService.isCommitObjectId(run, repository, reviewBaseHeadSha)) {
                throw new ValidationException("Review baseline is not a commit for repository " + repository.alias());
            }
        }
        return Optional.of(metadata);
    }

    private Optional<JsonNode> returnedGateCandidatePayload(GateInstanceEntity gate) {
        String payloadJson = TextUtil.trimToNull(gate.getPayloadJson());
        if (payloadJson == null) {
            return Optional.empty();
        }
        try {
            JsonNode payload = objectMapper.readTree(payloadJson);
            if (payload == null
                    || !payload.isObject()
                    || !payload.has("review_base_head_shas")
                    || !payload.has("takeover_completed_at")) {
                return Optional.empty();
            }
            return Optional.of(payload);
        } catch (JsonProcessingException ex) {
            return Optional.empty();
        }
    }

    private GateReviewMetadata parseGateReviewMetadata(JsonNode payload) {
        Map<String, String> reviewBaseHeadShas = new LinkedHashMap<>();
        JsonNode reviewBases = payload.get("review_base_head_shas");
        boolean reviewBaseHeadShasPresent = payload.has("review_base_head_shas");
        boolean reviewBaseHeadShasValid = reviewBaseHeadShasPresent && reviewBases.isObject();
        if (reviewBaseHeadShasValid) {
            reviewBases.fields().forEachRemaining(entry -> {
                String alias = TextUtil.trimToNull(entry.getKey());
                String sha = entry.getValue().isTextual()
                        ? TextUtil.trimToNull(entry.getValue().textValue())
                        : null;
                if (alias != null && isFullObjectId(sha)) {
                    reviewBaseHeadShas.put(alias, sha);
                }
            });
            reviewBaseHeadShasValid = !reviewBaseHeadShas.isEmpty()
                    && reviewBaseHeadShas.size() == reviewBases.size();
        }
        boolean primaryReviewBaseHeadShaPresent = payload.has("review_base_head_sha");
        String primaryReviewBaseHeadSha = primaryReviewBaseHeadShaPresent
                ? textualPayloadValue(payload, "review_base_head_sha")
                : null;
        boolean primaryReviewBaseHeadShaValid = primaryReviewBaseHeadShaPresent
                && isFullObjectId(primaryReviewBaseHeadSha);
        boolean completionModePresent = payload.has("takeover_completion_mode");
        String completionMode = completionModePresent
                ? textualPayloadValue(payload, "takeover_completion_mode")
                : null;
        boolean completionModeValid = completionModePresent && "return_to_gate".equals(completionMode);
        boolean takeoverCompletedAtPresent = payload.has("takeover_completed_at");
        boolean takeoverCompleted = takeoverCompletedAtPresent
                && isInstant(textualPayloadValue(payload, "takeover_completed_at"));
        return new GateReviewMetadata(
                reviewBaseHeadShas.isEmpty() ? Map.of() : Map.copyOf(reviewBaseHeadShas),
                reviewBaseHeadShasPresent,
                reviewBaseHeadShasValid,
                primaryReviewBaseHeadSha,
                primaryReviewBaseHeadShaPresent,
                primaryReviewBaseHeadShaValid,
                completionMode,
                completionModePresent,
                completionModeValid,
                takeoverCompletedAtPresent,
                takeoverCompleted
        );
    }

    private boolean isFullObjectId(String value) {
        return value != null && FULL_OBJECT_ID_PATTERN.matcher(value).matches();
    }

    private boolean isInstant(String value) {
        if (value == null) {
            return false;
        }
        try {
            Instant.parse(value);
            return true;
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    private String textualPayloadValue(JsonNode payload, String fieldName) {
        JsonNode value = payload.get(fieldName);
        return value != null && value.isTextual() ? TextUtil.trimToNull(value.textValue()) : null;
    }

    private String reviewBaseHeadSha(
            GateReviewMetadata metadata,
            RunRepositoryWorkspace repository
    ) {
        String repositoryReviewBaseHeadSha = metadata.reviewBaseHeadShas().get(repository.alias());
        if (repositoryReviewBaseHeadSha != null) {
            return repositoryReviewBaseHeadSha;
        }
        throw new ValidationException("Review baseline is missing for repository " + repository.alias());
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
                    "local".equals(takeoverMode),
                    extractRepositoryBaseHeadShas(payload)
            );
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Takeover payload is invalid");
        }
    }

    private Map<String, String> extractRepositoryBaseHeadShas(JsonNode payload) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonNode legacyNode = payload.get("takeover_repository_base_head_shas");
        if (legacyNode != null && legacyNode.isObject()) {
            legacyNode.fields().forEachRemaining(entry -> {
                String alias = TextUtil.trimToNull(entry.getKey());
                String sha = TextUtil.trimToNull(entry.getValue().asText(null));
                if (alias != null && sha != null) {
                    result.put(alias, sha);
                }
            });
        }
        JsonNode repositoriesNode = payload.get("takeover_repositories");
        if (repositoriesNode != null && repositoriesNode.isArray()) {
            repositoriesNode.forEach(repositoryNode -> {
                String alias = TextUtil.trimToNull(repositoryNode.path("alias").asText(null));
                String sha = TextUtil.trimToNull(repositoryNode.path("base_head_sha").asText(null));
                if (alias != null && sha != null) {
                    result.put(alias, sha);
                }
            });
        }
        return result.isEmpty() ? Map.of() : result;
    }

    private record TakeoverMetadata(
            String branch,
            String baseHeadSha,
            String remoteName,
            boolean localMode,
            Map<String, String> repositoryBaseHeadShas
    ) {}

    private record GateReviewMetadata(
            Map<String, String> reviewBaseHeadShas,
            boolean reviewBaseHeadShasPresent,
            boolean reviewBaseHeadShasValid,
            String primaryReviewBaseHeadSha,
            boolean primaryReviewBaseHeadShaPresent,
            boolean primaryReviewBaseHeadShaValid,
            String completionMode,
            boolean completionModePresent,
            boolean completionModeValid,
            boolean takeoverCompletedAtPresent,
            boolean takeoverCompleted
    ) {}

    private record TakeoverReviewState(
            String baseHeadSha,
            String reviewHeadSha
    ) {}

    private record SecureRunScopeFile(
            long size,
            byte[] content
    ) {}

    private record RepositoryPath(
            RunRepositoryWorkspace repository,
            String repoRelativePath
    ) {}
}
