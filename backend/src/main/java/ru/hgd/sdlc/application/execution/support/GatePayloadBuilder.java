package ru.hgd.sdlc.application.execution.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class GatePayloadBuilder {

    private static final Logger log = LoggerFactory.getLogger(GatePayloadBuilder.class);

    private final HumanApprovalContract approvalContract;
    private final HumanInputArtifactResolver humanInputArtifactResolver;
    private final ArtifactPathResolver artifactPathResolver;
    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;
    private final RunWorkspacePaths runWorkspacePaths;
    private final JsonPayloads jsonPayloads;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ActiveArtifactVersionResolver activeVersions;
    private final GitReviewService gitReviewService;
    private final AuditTxService auditTxService;
    private final RunScopeSnapshotService runScopeSnapshotService;
    private GateSubmissionValidator inputValidator;
    private GateApproveCommitService approvalCommits;

    @Autowired
    void setApprovalCommits(GateApproveCommitService approvalCommits) {
        this.approvalCommits = approvalCommits;
    }

    @Autowired
    void setInputValidator(GateSubmissionValidator inputValidator) {
        this.inputValidator = inputValidator;
    }


    @Autowired
    public GatePayloadBuilder(
            HumanInputArtifactResolver humanInputArtifactResolver,
            ArtifactPathResolver artifactPathResolver,
            WorkspacePort workspacePort,
            WorkspaceFs workspaceFs,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            GitReviewService gitReviewService,
            AuditTxService auditTxService,
            RunScopeSnapshotService runScopeSnapshotService,
            HumanApprovalContract approvalContract,
            ActiveArtifactVersionResolver activeVersions
    ) {
        this.approvalContract = approvalContract;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
        this.artifactPathResolver = artifactPathResolver;
        this.workspacePort = workspacePort;
        this.workspaceFs = workspaceFs;
        this.runWorkspacePaths = runWorkspacePaths;
        this.jsonPayloads = jsonPayloads;
        this.artifactVersionRepository = artifactVersionRepository;
        this.gitReviewService = gitReviewService;
        this.auditTxService = auditTxService;
        this.runScopeSnapshotService = runScopeSnapshotService;
        this.activeVersions = activeVersions;
    }

    public GatePayloadBuilder(HumanInputArtifactResolver humanInputArtifactResolver,
            ArtifactPathResolver artifactPathResolver, WorkspacePort workspacePort, WorkspaceFs workspaceFs,
            RunWorkspacePaths runWorkspacePaths, JsonPayloads jsonPayloads,
            ExecutionArtifactVersionRepository artifactVersionRepository, GitReviewService gitReviewService,
            AuditTxService auditTxService, RunScopeSnapshotService runScopeSnapshotService,
            HumanApprovalContract approvalContract) {
        this(humanInputArtifactResolver, artifactPathResolver, workspacePort, workspaceFs, runWorkspacePaths,
                jsonPayloads, artifactVersionRepository, gitReviewService, auditTxService,
                runScopeSnapshotService, approvalContract, null);
    }

    public String buildGatePayload(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return buildGatePayload(run, node, execution, false);
    }

    public String buildOwnedGatePayload(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return buildGatePayload(run, node, execution, true);
    }

    private String buildGatePayload(RunEntity run, NodeModel node, NodeExecutionEntity execution,
            boolean owned) {
        Map<String, Object> payload = new LinkedHashMap<>();
        String nodeKind = normalizeNodeKind(node);
        if (NodeKind.HUMAN_APPROVAL.equals(nodeKind) || NodeKind.HUMAN_INPUT.equals(nodeKind)) {
            payload.put("rework_mode", "keep");
            payload.put("rework_keep_changes", true);
            payload.put("rework_keep_changes_selectable", true);
            payload.put("rework_discard_available", true);
        }
        if (NodeKind.HUMAN_APPROVAL.equals(nodeKind)) {
            approvalContract.requireRun(run);
            payload.put(HumanApprovalContract.KEY, HumanApprovalContract.VERSION);
            payload.put("assignee_role", HumanApprovalContract.assignee(node).name());
            payload.put("reviewers", HumanApprovalContract.reviewers(node));
        }
        var reviewHeads = appendGitSummaryPayload(run, payload, nodeKind, execution);
        if (owned && NodeKind.HUMAN_APPROVAL.equals(nodeKind)) {
            payload.put(GateApproveCommitService.REVIEW_HEAD_SHAS, reviewHeads);
            payload.put(GateApproveCommitService.REVIEW_TREE_SHAS, approvalCommits.captureReviewTreeShas(run, reviewHeads));
        }
        if (NodeKind.HUMAN_INPUT.equals(nodeKind)) {
            List<Map<String, Object>> humanInputArtifacts = resolveHumanInputOutputArtifacts(run, node, execution, owned);
            if (!humanInputArtifacts.isEmpty()) {
                payload.put("human_input_artifacts", humanInputArtifacts);
            }
        } else {
            List<Map<String, Object>> contextArtifacts = resolveGateContextArtifacts(run, node);
            if (!contextArtifacts.isEmpty()) {
                payload.put("execution_context_artifacts", contextArtifacts);
            }
        }
        String inputArtifactKey = TextUtil.trimToNull(node.getInputArtifact());
        if (inputArtifactKey != null) {
            ArtifactVersionEntity inputArtifact = (run.usesPerAttemptCheckpoints()
                    ? activeVersions.latestActiveByKey(run.getId(), inputArtifactKey)
                    : artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(run.getId(), inputArtifactKey))
                    .orElse(null);
            if (run.usesPerAttemptCheckpoints() && (inputArtifact == null
                    || !workspacePort.exists(Path.of(inputArtifact.getPath()))
                    || workspacePort.isDirectory(Path.of(inputArtifact.getPath())))) {
                throw new RunStepService.NodeFailureException("MISSING_EXECUTION_CONTEXT",
                        "Active gate input artifact is missing: " + inputArtifactKey, false);
            }
            if (inputArtifact != null) {
                String content = readFileContent(Path.of(inputArtifact.getPath()));
                payload.put("input_artifact_key", inputArtifactKey);
                payload.put("input_artifact_version_id", inputArtifact.getId().toString());
                payload.put("input_artifact_path", inputArtifact.getPath());
                if (content != null) {
                    payload.put("input_artifact_content", content);
                }
            }
        }
        String outputArtifactKey = TextUtil.trimToNull(node.getOutputArtifact());
        if (outputArtifactKey != null) {
            payload.put("output_artifact_key", outputArtifactKey);
        }
        String userInstructions = TextUtil.trimToNull(node.getInstruction());
        if (userInstructions != null) {
            payload.put("user_instructions", userInstructions);
        }
        if (payload.isEmpty()) {
            return null;
        }
        return jsonPayloads.toJson(payload);
    }

    public void createHumanInputOutputFiles(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        List<HumanInputEditableArtifact> editableArtifacts = humanInputArtifactResolver.resolve(run, node, execution);
        for (HumanInputEditableArtifact artifact : editableArtifacts) {
            Path sourcePath = Path.of(artifact.sourcePath());
            Path outputPath = artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", artifact.path());
            workspaceFs.createDirectories(outputPath.getParent());
            if (workspacePort.exists(sourcePath) && !workspacePort.isDirectory(sourcePath)) {
                try {
                    workspacePort.copy(sourcePath, outputPath, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) {
                    throw new ValidationException("Failed to copy human_input artifact: " + artifact.path());
                }
            } else if (!workspacePort.exists(outputPath)) {
                workspaceFs.writeFile(outputPath, new byte[0]);
            }
            String checksum = workspaceFs.fileChecksumOrNull(outputPath);
            long size = workspaceFs.fileSize(outputPath);
            if (run.usesPerAttemptCheckpoints()) {
                auditTxService.recordArtifactVersion(
                        run.getId(), execution.getId(), execution.getNodeId(), artifact.artifactKey(),
                        outputPath.toString(), ArtifactScope.RUN, ArtifactKind.HUMAN_INPUT, checksum, size);
            } else {
                auditTxService.recordArtifactVersion(
                        run.getId(), execution.getNodeId(), artifact.artifactKey(),
                        outputPath.toString(), ArtifactScope.RUN, ArtifactKind.HUMAN_INPUT, checksum, size);
            }
        }
    }

    private Map<String, String> appendGitSummaryPayload(
            RunEntity run,
            Map<String, Object> payload,
            String nodeKind,
            NodeExecutionEntity execution
    ) {
        Map<String, String> reviewBaseHeadShas = gitReviewService.captureReviewBaseHeadShas(run);
        payload.put("review_base_head_shas", reviewBaseHeadShas);
        String primaryReviewBaseHeadSha = reviewBaseHeadShas.get(gitReviewService.primaryRepositoryAlias(run));
        if (primaryReviewBaseHeadSha != null) {
            payload.put("review_base_head_sha", primaryReviewBaseHeadSha);
        }
        List<GitChangeEntry> changes = gitReviewService.listGitChanges(run);
        int addedLines = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removedLines = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        // Намеренно без ключа "produced": это persisted summary-payload гейта (счётчики inbox/run-detail),
        // а бейдж produced_artifacts рисуется по живому эндпоинту /gates/{id}/changes (RuntimeRestMapper).
        // Не добавлять сюда produced, чтобы не расходить два источника git-changes.
        payload.put("git_changes", changes.stream().map(entry -> jsonPayloads.mapOf(
                "path", entry.path(),
                "workspace_path", entry.workspacePath(),
                "status", entry.status(),
                "added", entry.added(),
                "removed", entry.removed(),
                "is_binary", entry.binary())).toList());
        List<RunScopeChangeEntry> runScopeChanges = runScopeSnapshotService.listRunScopeChanges(run, execution);
        payload.put("run_scope_changes", runScopeChanges.stream().map(entry -> jsonPayloads.mapOf(
                "path", entry.path(),
                "status", entry.status(),
                "size_bytes", entry.sizeBytes(),
                "checksum", entry.checksum())).toList());
        payload.put("git_summary", jsonPayloads.mapOf(
                "files_changed", changes.size(),
                "added_lines", addedLines,
                "removed_lines", removedLines,
                "status_label", NodeKind.HUMAN_INPUT.equals(nodeKind) ? "Awaiting input" : "Ready for review"));
        return reviewBaseHeadShas;
    }

    private List<Map<String, Object>> resolveGateContextArtifacts(RunEntity run, NodeModel node) {
        List<Map<String, Object>> result = new ArrayList<>();
        List<ExecutionContextEntry> entries =
                node.getExecutionContext() == null ? List.of() : node.getExecutionContext();
        for (ExecutionContextEntry entry : entries) {
            if (entry == null || entry.getType() == null) {
                continue;
            }
            String type = TextUtil.normalize(entry.getType());
            if (!"artifact_ref".equals(type)) {
                continue;
            }
            String fileName = TextUtil.trimToNull(entry.getPath());
            if (fileName == null) {
                continue;
            }
            Path path = artifactPathResolver.resolveArtifactRefPath(run, entry.getNodeId(), entry.getScope(), fileName);
            if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                if (run.usesPerAttemptCheckpoints() && Boolean.TRUE.equals(entry.getRequired())) {
                    throw new RunStepService.NodeFailureException("MISSING_EXECUTION_CONTEXT",
                            "Required gate artifact_ref is missing: " + fileName, false);
                }
                continue;
            }
            String content = readFileContent(path);
            Map<String, Object> artifactInfo = new LinkedHashMap<>();
            artifactInfo.put("artifact_key", artifactPathResolver.artifactKeyForPath(fileName));
            artifactInfo.put("source_node_id", entry.getNodeId() == null ? "" : entry.getNodeId());
            artifactInfo.put("path", path.toString());
            if (content != null) {
                artifactInfo.put("content", content);
            }
            result.add(artifactInfo);
        }
        return result;
    }

    private List<Map<String, Object>> resolveHumanInputOutputArtifacts(
            RunEntity run, NodeModel node, NodeExecutionEntity execution, boolean freezeInputHashes) {
        List<Map<String, Object>> result = new ArrayList<>();
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runRoot);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        for (HumanInputEditableArtifact artifact : humanInputArtifactResolver.resolve(run, node, execution)) {
            var ownedTarget = freezeInputHashes ? inputValidator.resolveOwnedInputTarget(run, execution, artifact) : null;
            Path outputPath = ownedTarget == null
                    ? artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", artifact.path())
                    : ownedTarget.path();
            String workspacePath = ownedTarget == null ? toWorkspaceDisplayPath(outputPath, runScopeRoot, projectRoot)
                    : relativeInputPath(runRoot, outputPath);
            var ownedSnapshot = ownedTarget == null ? null : readOwnedInputSnapshot(runRoot, outputPath);
            String content = ownedSnapshot == null ? readFileContent(outputPath) : ownedSnapshot.content();
            var snapshot = jsonPayloads.mapOf(
                    "artifact_key", artifact.artifactKey(),
                    "path", artifact.path(),
                    "workspace_path", workspacePath,
                    "scope", artifact.scope(),
                    "required", artifact.required(),
                    "source_node_id", artifact.sourceNodeId(),
                    "source_artifact_version_id", artifact.sourceArtifactVersionId(),
                    "source_path", artifact.sourcePath(),
                    "content", content);
            if (ownedTarget != null) {
                snapshot.put("target_scope", ownedTarget.scope());
                snapshot.put("repository_alias", ownedTarget.repositoryAlias());
                snapshot.put("expected_previous_sha", ownedSnapshot.sha256());
            }
            result.add(snapshot);
        }
        return result;
    }

    private String relativeInputPath(Path runRoot, Path outputPath) {
        var root = runRoot.toAbsolutePath().normalize();
        var output = outputPath.toAbsolutePath().normalize();
        if (!output.startsWith(root) || output.equals(root)) {
            throw new ValidationException("Editable input is outside the Run workspace");
        }
        return root.relativize(output).toString().replace('\\', '/');
    }

    private OwnedInputSnapshot readOwnedInputSnapshot(Path root, Path output) {
        try {
            var bytes = workspacePort.readFileSecurely(root, output, 512_000);
            if (bytes.size() > 512_000) {
                return new OwnedInputSnapshot(null, workspacePort.checksumFileSecurely(root, output));
            }
            return new OwnedInputSnapshot(new String(bytes.content(), StandardCharsets.UTF_8),
                    ChecksumUtil.sha256(bytes.content()));
        } catch (java.nio.file.NoSuchFileException missing) {
            return new OwnedInputSnapshot(null, null);
        } catch (IOException failure) {
            throw new ValidationException("Cannot read the input snapshot");
        }
    }

    private record OwnedInputSnapshot(String content, String sha256) {}

    private String toWorkspaceDisplayPath(Path outputPath, Path runScopeRoot, Path projectRoot) {
        Path normalizedOutput = outputPath.toAbsolutePath().normalize();
        Path normalizedRunScopeRoot = runScopeRoot.toAbsolutePath().normalize();
        if (normalizedOutput.startsWith(normalizedRunScopeRoot)) {
            String runScopeRelative = normalizedRunScopeRoot.relativize(normalizedOutput).toString().replace('\\', '/');
            return ".hgsdlc/" + runScopeRelative;
        }
        Path normalizedProjectRoot = projectRoot.toAbsolutePath().normalize();
        try {
            if (normalizedOutput.startsWith(normalizedProjectRoot)) {
                return normalizedProjectRoot.relativize(normalizedOutput).toString().replace('\\', '/');
            }
        } catch (Exception ex) {
            // fall through to absolute fallback below
        }
        return normalizedOutput.toString().replace('\\', '/');
    }

    private String readFileContent(Path path) {
        if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            long size = workspacePort.size(path);
            if (size > 512_000) {
                return null;
            }
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("Failed to read artifact content: path={}", path, ex);
            return null;
        }
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = TextUtil.normalize(kind);
        if (NodeKind.EXTERNAL_COMMAND.equals(normalized)) {
            return NodeKind.COMMAND;
        }
        return normalized;
    }

}
