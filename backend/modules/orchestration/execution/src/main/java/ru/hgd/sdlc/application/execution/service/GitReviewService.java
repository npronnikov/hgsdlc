package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalGateReviewReader;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RepositoryChangesResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunGitReviewRefs;
import ru.hgd.sdlc.application.execution.support.RunArtifactSourceReader;
import ru.hgd.sdlc.application.execution.support.VisualHtmlAnchor;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class GitReviewService implements LocalGateReviewReader {
    @org.springframework.beans.factory.annotation.Autowired
    private ActiveArtifactVersionResolver activeArtifactVersions;
    private static final Pattern FULL_OBJECT_ID_PATTERN = Pattern.compile("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})");

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ObjectMapper objectMapper;
    private final GateDecisionPolicyService gatePolicy;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunGitReviewRefs gitRefs;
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
            @Qualifier("runGitReviewRefs") RunGitReviewRefs gitRefs,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RunGitReviewCore gitReviewCore,
            WorkspacePort workspacePort,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunScopeSnapshotService runScopeSnapshotService,
            GateDecisionPolicyService gatePolicy
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.objectMapper = objectMapper;
        this.gatePolicy = gatePolicy;
        this.runWorkspacePaths = runWorkspacePaths;
        this.gitRefs = gitRefs;
        this.artifactVersionRepository = artifactVersionRepository;
        this.gitReviewCore = gitReviewCore;
        this.workspacePort = workspacePort;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.projectWorkspacePathResolver = new ProjectWorkspacePathResolver(runWorkspacePaths, runRepositoryWorkspaceService);
        this.runScopeSnapshotService = runScopeSnapshotService;
    }

    @Override
    @Transactional(readOnly = true)
    public GateChangesResult collectGateChanges(UUID gateId, User user) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        FlowModel flowModel = gatePolicy.parseFlowSnapshot(run);
        NodeModel node = gatePolicy.requireNode(flowModel, gate.getNodeId());
        gatePolicy.enforceGateReadRole(node, user);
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
            var visibleChanges = excludeCurrentHumanInputEditableArtifacts(gate, changes);
            changes = visibleChanges;
            repositories = repositories.stream()
                    .map(repository -> repository.withChanges(repository.changes().stream().filter(visibleChanges::contains).toList()))
                    .filter(repository -> !repository.changes().isEmpty())
                    .toList();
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
            var visibleChanges = excludeCurrentHumanInputEditableArtifacts(gate, changes);
            changes = visibleChanges;
            repositories = repositories.stream()
                    .map(repository -> repository.withChanges(repository.changes().stream().filter(visibleChanges::contains).toList()))
                    .filter(repository -> !repository.changes().isEmpty())
                    .toList();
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
                runRepositoryWorkspaceService.repositoriesForRun(run).getFirst()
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

        Optional<String> runScopeFocus = (run.usesPerAttemptCheckpoints()
                ? activeArtifactVersions.activeProducedByRun(run.getId())
                : artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(run.getId())).stream()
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

    @Override
    @Transactional(readOnly = true)
    public GateDiffResult buildGateDiff(UUID gateId, String path, String reviewHeadSha, User user) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        FlowModel flowModel = gatePolicy.parseFlowSnapshot(run);
        NodeModel node = gatePolicy.requireNode(flowModel, gate.getNodeId());
        gatePolicy.enforceGateReadRole(node, user);
        if (isRunScopeReviewPath(path)) {
            return buildRunScopeGateFile(gate, run, path);
        }
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            return buildTakeoverGateDiff(gate, run, path, reviewHeadSha);
        }
        RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
        String headSha = actualHeadSha(run, repositoryPath.repository());
        Optional<GateReviewMetadata> reviewMetadata = returnedGateReviewMetadata(gate, run);
        String baseSha = reviewMetadata.map(metadata -> reviewBaseHeadSha(metadata, repositoryPath.repository()))
                .orElse(headSha);
        return repositoryDiff(gate, run, repositoryPath, baseSha, headSha, true);
    }

    public VisualSource readVisualSource(GateInstanceEntity gate, RunEntity run,
            VisualSourceRequest request, User actor) {
        boolean artifact = request.artifactContext() != null;
        String path = artifact ? request.artifactContext().workspacePath() : request.filePath();
        if (path == null || path.length() > 2048 || path.isBlank() || !path.equals(path.trim()) || path.startsWith("/")
                || path.contains("\\") || path.contains(":") || path.indexOf('\0') >= 0
                || Arrays.stream(path.split("/", -1)).anyMatch(segment -> segment.isEmpty()
                        || segment.equals(".") || segment.equals("..") || segment.equalsIgnoreCase(".git"))
                || !(RunGitReviewCore.isHtmlPath(path) || path.toLowerCase(Locale.ROOT).endsWith(".svg"))) {
            throw new ValidationException("A canonical HTML or SVG file path is required");
        }
        if (RunCodePathVisibility.isHidden(path.toLowerCase(Locale.ROOT))) throw new NotFoundException("Visual file not found");
        if (artifact) {
            if (request.repositoryAlias() != null || request.filePath() != null || request.diffSide() != null
                    || request.baseSha() != null || request.headSha() != null || !path.startsWith(".hgsdlc/nodes/")
                    || request.artifactContext().contentSha256() == null
                    || !request.artifactContext().contentSha256().matches("[0-9a-f]{64}")) {
                throw new ValidationException("A complete run artifact source is required");
            }
            var diff = buildGateDiff(gate.getId(), path, null, actor);
            var saved = diff.artifactContext();
            if (saved == null || diff.binary() || diff.tooLarge() || diff.deleted()
                    || !path.equals(saved.workspacePath()) || saved.producerNodeExecutionId() == null
                    || !saved.contentSha256().equals(request.artifactContext().contentSha256())) {
                throw new ConflictException("STALE_ARTIFACT_SOURCE: Source changed or is unavailable");
            }
            Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
            Path resolved = root.resolve(path).normalize();
            boolean registered = artifactVersionRepository.findProducedByNodeExecutionId(saved.producerNodeExecutionId()).stream()
                    .filter(version -> run.getId().equals(version.getRunId()) && version.getScope() == ArtifactScope.RUN
                            && version.getKind() == ArtifactKind.PRODUCED)
                    .anyMatch(version -> Path.of(version.getPath()).toAbsolutePath().normalize().equals(resolved));
            if (!registered) throw new ValidationException("The visual run artifact is not registered");
            byte[] bytes = readBoundedVisualFile(root, resolved);
            String normalized = RunArtifactSourceReader.normalize(
                    new String(bytes, StandardCharsets.UTF_8));
            if (!saved.contentSha256().equals(ChecksumUtil.sha256(normalized))) {
                throw new ConflictException("STALE_ARTIFACT_SOURCE: Source changed during visual confirmation");
            }
            return new VisualSource(bytes, saved);
        }
        String alias = request.repositoryAlias();
        String side = request.diffSide();
        if (alias == null || alias.isBlank() || alias.contains("/") || alias.contains("\\") || Arrays.stream(path.split("/")).anyMatch(".hgsdlc"::equalsIgnoreCase)
                || !("BASE".equals(side) || "HEAD".equals(side)) || !isFullObjectId(request.baseSha())
                || !isFullObjectId(request.headSha())) {
            throw new ValidationException("A complete repository source is required");
        }
        var repository = runRepositoryWorkspaceService.repositoriesForRun(run).stream()
                .filter(repo -> alias.equals(repo.alias())).findFirst()
                .orElseThrow(() -> new ValidationException("Repository alias does not belong to this Run"));
        var diff = buildGateDiff(gate.getId(), alias + "/" + path, request.headSha(), actor);
        if (diff.binary() || diff.tooLarge() || diff.deleted() || !alias.equals(diff.repositoryAlias())
                || !path.equals(diff.filePath()) || !gate.getId().equals(diff.gateId()) || !run.getId().equals(diff.runId())
                || !request.baseSha().equals(diff.baseSha()) || !request.headSha().equals(diff.headSha())) {
            throw new ConflictException("The selected file is no longer at the displayed diff");
        }
        String text = "BASE".equals(side) ? diff.originalContent() : diff.modifiedContent();
        if (text == null) throw new ConflictException("The selected visual source is unavailable");
        if (diff.workingTree() && "HEAD".equals(side)) {
            byte[] bytes = readBoundedVisualFile(repository.root(), repository.root().resolve(path));
            if (!text.equals(new String(bytes, StandardCharsets.UTF_8))) {
                throw new ConflictException("The selected file changed during visual confirmation");
            }
            return new VisualSource(bytes, null);
        }
        String revision = "BASE".equals(side) ? request.baseSha() : request.headSha();
        var blob = gitReviewCore.describeRevisionBlob(run, repository, revision, path);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (!blob.exists() || blob.binary() || blob.size() != bytes.length || blob.size() > VisualHtmlAnchor.MAX_BYTES) {
            throw new ValidationException("The selected visual revision is unavailable or exceeds preview limits");
        }
        return new VisualSource(bytes, null);
    }

    private byte[] readBoundedVisualFile(Path root, Path path) {
        try {
            var file = workspacePort.readFileSecurely(root, path, VisualHtmlAnchor.MAX_BYTES);
            if (file.size() > VisualHtmlAnchor.MAX_BYTES
                    || file.content().length != file.size()) throw new ValidationException("Visual source exceeds the preview limit");
            return file.content();
        } catch (IOException ex) {
            throw new ValidationException("Secure visual file access is unavailable");
        }
    }

    public record VisualSourceRequest(String repositoryAlias, String filePath, String diffSide, String baseSha,
            String headSha, RunArtifactContext artifactContext) {}

    public record VisualSource(byte[] bytes, RunArtifactContext artifact) {}

    private String actualHeadSha(RunEntity run, RunRepositoryWorkspace repository) {
        String sha = gitRefs.resolveHead(run, repository);
        if (!isFullObjectId(sha)) throw new ValidationException("Repository HEAD is not a full commit SHA");
        return sha;
    }

    /** BASE is originalContent; HEAD is modifiedContent, which may be the uncommitted working tree. */
    private GateDiffResult repositoryDiff(GateInstanceEntity gate, RunEntity run, RepositoryPath repositoryPath,
            String baseSha, String headSha, boolean workingTree) {
        if (!isFullObjectId(baseSha) || !isFullObjectId(headSha)) {
            throw new ValidationException("Review diff requires actual base/head commit SHA");
        }
        RunGitReviewCore.DiffBase base = workingTree ? new RunGitReviewCore.WorkingTreeBase(baseSha)
                : new RunGitReviewCore.RangeBase(baseSha, headSha);
        var fileDiff = gitReviewCore.buildFileDiff(run, repositoryPath.repository(), base, repositoryPath.repoRelativePath());
        return new GateDiffResult(gate.getId(), run.getId(), fileDiff.path(), fileDiff.patch(),
                fileDiff.originalContent(), fileDiff.modifiedContent(), false, false, false,
                repositoryPath.repository().alias(), repositoryPath.repoRelativePath(), baseSha, headSha, workingTree);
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
                .orElse(null);
        // Current human_input outputs are editable but excluded from the snapshot of completed steps.
        boolean editableInputArtifact = gate.getGateKind() == GateKind.HUMAN_INPUT
                && extractHumanInputEditableWorkspacePaths(gate.getPayloadJson()).stream()
                .filter(this::isRunScopeReviewPath)
                .anyMatch(editablePath -> relative.equals(canonicalRunScopePath(editablePath).orElse(null)));
        if (reviewEntry == null && !editableInputArtifact) {
            throw new NotFoundException("File not found: " + path);
        }
        var producer = producerForRunPath(run, relative);
        return new ru.hgd.sdlc.application.execution.support.RunArtifactSourceReader(workspacePort, runWorkspacePaths)
                .read(gate.getId(), run, relative,
                        reviewEntry != null && "deleted".equalsIgnoreCase(TextUtil.trimToNull(reviewEntry.status())),
                        producer == null ? null : producer.getNodeId(), producer == null ? null : producer.getId(),
                        producer == null ? null : producer.getAttemptNo());
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository sourceExecutions;

    private ru.hgd.sdlc.domain.execution.NodeExecutionEntity producerForRunPath(RunEntity run, String relative) {
        String[] parts = relative.split("/", 4);
        if (parts.length < 4 || !"nodes".equals(parts[0]) || !parts[2].matches("attempt-[1-9][0-9]*") || sourceExecutions == null) return null;
        var candidates = sourceExecutions.findByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), parts[1]).stream()
                .filter(execution -> ("attempt-" + execution.getAttemptNo()).equals(parts[2])).toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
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

    /** Working-tree changes against HEAD; used by gate review and gate payload building. */
    public List<GitChangeEntry> listGitChanges(RunEntity run) {
        return flattenRepositoryChanges(collectRepositoryChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD")));
    }

    public Map<String, String> captureReviewBaseHeadShas(RunEntity run) {
        Map<String, String> result = new LinkedHashMap<>();
        for (RunRepositoryWorkspace repository : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            result.put(repository.alias(), gitRefs.resolveHead(run, repository));
        }
        return result;
    }

    public String primaryRepositoryAlias(RunEntity run) {
        return runRepositoryWorkspaceService.repositoriesForRun(run).getFirst().alias();
    }

    private List<RepositoryChangesResult> collectRepositoryChanges(RunEntity run, RunGitReviewCore.DiffBase base) {
        return collectRepositoryChanges(run, ignored -> base);
    }

    private List<RepositoryChangesResult> collectRepositoryChanges(
            RunEntity run,
            Function<RunRepositoryWorkspace, RunGitReviewCore.DiffBase> baseResolver
    ) {
        return runRepositoryWorkspaceService.repositoriesForRun(run).stream()
                .map(repository -> {
                    var comparison = baseResolver.apply(repository);
                    var changes = gitReviewCore.listChanges(run, repository, comparison);
                    var result = RepositoryChangesResult.from(repository.alias(), changes);
                    if (comparison instanceof RunGitReviewCore.RangeBase range) {
                        return result.withComparison(range.baseRef(), range.headRef(), false);
                    }
                    String head = gitRefs.resolveHead(run, repository);
                    var working = (RunGitReviewCore.WorkingTreeBase) comparison;
                    String base = "HEAD".equals(working.ref()) ? head : working.ref();
                    return result.withComparison(base, head, true);
                })
                .toList();
    }

    private List<GitChangeEntry> flattenRepositoryChanges(List<RepositoryChangesResult> repositories) {
        return repositories.stream()
                .flatMap(repository -> repository.changes().stream())
                .toList();
    }

    private List<RepositoryChangesResult> excludeGateAskRuntimePaths(List<RepositoryChangesResult> repositories) {
        return repositories.stream()
                .map(repository -> repository.withChanges(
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

    private RepositoryPath resolveRepositoryPath(RunEntity run, String path) {
        ProjectWorkspacePathResolution resolution;
        try {
            resolution = projectWorkspacePathResolver.resolveProjectPath(run, path);
        } catch (NodeFailureException ex) {
            throw new ValidationException(ex.getMessage());
        }
        RunRepositoryWorkspace repository = runRepositoryWorkspaceService.repositoriesForRun(run).stream()
                .filter(candidate -> candidate.alias().equals(resolution.repoSlug()))
                .findFirst()
                .orElseThrow(() -> new ValidationException("Run repository binding is missing: " + resolution.repoSlug()));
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
                .map(repository -> repository.withChanges(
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
        RepositoryPath repositoryPath = resolveRepositoryPath(run, path);
        if (metadata.localMode()) {
            return repositoryDiff(gate, run, repositoryPath,
                    takeoverBaseHeadSha(metadata, repositoryPath.repository(), defaultRepositoryAlias(run)),
                    actualHeadSha(run, repositoryPath.repository()), true);
        }
        TakeoverReviewState reviewState = resolveTakeoverReviewState(gate, run, repositoryPath.repository(), reviewHeadSha);
        return repositoryDiff(gate, run, repositoryPath, reviewState.baseHeadSha(), reviewState.reviewHeadSha(), false);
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
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        String defaultRepositoryAlias = repositories.getFirst().alias();
        for (RunRepositoryWorkspace repository : repositories) {
            String branchName = repository.alias().equals(defaultRepositoryAlias)
                    ? metadata.branch()
                    : takeoverBranchName(metadata, repository);
            String headSha = gitRefs.fetchBranch(run, repository, metadata.remoteName(), branchName);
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
                gitRefs.fetchBranch(run, repository, metadata.remoteName(), branchName)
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
        return runRepositoryWorkspaceService.repositoriesForRun(run).getFirst().alias();
    }

    private String takeoverBranchName(TakeoverMetadata metadata, RunRepositoryWorkspace repository) {
        String repositoryBranch = TextUtil.trimToNull(repository.workBranch());
        return repositoryBranch == null ? metadata.branch() : repositoryBranch;
    }

    private Optional<GateReviewMetadata> returnedGateReviewMetadata(GateInstanceEntity gate, RunEntity run) {
        if (gate.getStatus() != GateStatus.AWAITING_DECISION
                && gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS
                && !ru.hgd.sdlc.application.execution.support.HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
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

        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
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
            if (!gitRefs.isCommitObjectId(run, repository, reviewBaseHeadSha)) {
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

    private record RepositoryPath(
            RunRepositoryWorkspace repository,
            String repoRelativePath
    ) {}
}
