package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;

@Service
public class GateDecisionService {
    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TECH_APPROVER.name());

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final RuntimeStepTxService runtimeStepTxService;
    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final ProcessExecutionPort processExecutionPort;
    private final WorkspacePort workspacePort;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final ArtifactPathResolver artifactPathResolver;
    private final HumanInputArtifactResolver humanInputArtifactResolver;

    public GateDecisionService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            RuntimeStepTxService runtimeStepTxService,
            SettingsService settingsService,
            ObjectMapper objectMapper,
            ProcessExecutionPort processExecutionPort,
            WorkspacePort workspacePort,
            IdentityPort identityPort,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            ArtifactPathResolver artifactPathResolver,
            HumanInputArtifactResolver humanInputArtifactResolver
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.runtimeStepTxService = runtimeStepTxService;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.processExecutionPort = processExecutionPort;
        this.workspacePort = workspacePort;
        this.identityPort = identityPort;
        this.jsonPayloads = jsonPayloads;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.artifactPathResolver = artifactPathResolver;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
        if (command.artifacts() == null || command.artifacts().isEmpty()) {
            throw new ValidationException("artifacts are required");
        }

        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        if (gate.getGateKind() != GateKind.HUMAN_INPUT) {
            throw new ValidationException("Gate is not human_input");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (gate.getStatus() != GateStatus.AWAITING_INPUT && gate.getStatus() != GateStatus.FAILED_VALIDATION) {
            throw new ConflictException("Gate is not accepting input");
        }

        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, gate.getNodeId());
        enforceGateRole(node, user);

        String nodeKind = normalizeNodeKind(node);
        if (!"human_input".equals(nodeKind)) {
            throw new ValidationException("Current gate node is not human_input");
        }
        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        List<HumanInputEditableArtifact> allowedArtifacts = resolveHumanInputEditableArtifacts(run, node, gateExecution);
        Map<String, HumanInputEditableArtifact> allowedByComposite = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            allowedByComposite.put(artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()), allowed);
        }
        if (allowedByComposite.isEmpty()) {
            throw new ValidationException("human_input has no modifiable artifacts in execution_context");
        }
        Map<String, String> checksumBeforeEdit = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            Path outputPath = resolveProducedArtifactPath(run, gateExecution, allowed.scope(), allowed.path());
            checksumBeforeEdit.put(
                    artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()),
                    fileChecksumOrNull(outputPath)
            );
        }

        for (SubmittedArtifact artifact : command.artifacts()) {
            validateSubmittedArtifact(artifact);
            HumanInputEditableArtifact expected = allowedByComposite.get(
                    artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())
            );
            if (expected == null) {
                throw new ValidationException("Submitted artifact is not allowed for this human_input gate: "
                        + artifact.artifactKey() + " (" + artifact.path() + ")");
            }
            byte[] content = decodeBase64(artifact.contentBase64());
            Path path = resolveProducedArtifactPath(run, gateExecution, expected.scope(), expected.path());
            writeFile(path, content);
            recordArtifactVersion(
                    run,
                    gate.getNodeId(),
                    expected.artifactKey(),
                    path,
                    toArtifactScope(expected.scope()),
                    ArtifactKind.HUMAN_INPUT,
                    content.length
            );
        }
        List<String> validationErrors = validateHumanInputOutputs(run, gateExecution, allowedArtifacts, checksumBeforeEdit);
        if (!validationErrors.isEmpty()) {
            runtimeStepTxService.markGateValidationFailed(
                    run.getId(),
                    gate.getId(),
                    gate.getNodeExecutionId(),
                    trimToNull(command.comment()),
                    validationErrors
            );
            throw new UnprocessableEntityException(validationErrors.getFirst());
        }

        runtimeStepTxService.appendAudit(
                run.getId(),
                gate.getNodeExecutionId(),
                gate.getId(),
                "gate_input_submitted",
                ActorType.HUMAN,
                identityPort.resolveActorId(user),
                mapOf("comment", trimToNull(command.comment()))
        );
        GateInstanceEntity updatedGate = runtimeStepTxService.submitGateInput(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                trimToNull(command.comment())
        );
        Map<String, Object> submitSummary = buildGateSubmitStepSummary(node, gateExecution, trimToNull(command.comment()));
        String submitSummaryJson = toJson(submitSummary);
        runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), submitSummaryJson);
        applyTransition(run, null, updatedGate, node.getHandlerTransition("on_submit"), "on_submit");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Gate is not human_approval");
        }
        if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }

        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, gate.getNodeId());
        enforceGateRole(node, user);

        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        GateInstanceEntity updatedGate = runtimeStepTxService.approveGate(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                identityPort.resolveActorId(user),
                trimToNull(command.comment()),
                command.reviewedArtifactVersionIds()
        );
        Map<String, Object> approveSummary = buildGateApproveStepSummary(node, gateExecution, trimToNull(command.comment()));
        String approveSummaryJson = toJson(approveSummary);
        runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), approveSummaryJson);
        applyTransition(run, null, updatedGate, node.getHandlerTransition("on_approve"), "on_approve");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL && gate.getGateKind() != GateKind.HUMAN_INPUT) {
            throw new ValidationException("Gate does not support rework");
        }
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL && gate.getStatus() != GateStatus.AWAITING_DECISION) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (gate.getGateKind() == GateKind.HUMAN_INPUT
                && gate.getStatus() != GateStatus.AWAITING_INPUT
                && gate.getStatus() != GateStatus.FAILED_VALIDATION) {
            throw new ConflictException("Gate is not accepting input");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }

        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, gate.getNodeId());
        enforceGateRole(node, user);

        String transitionTarget = node.getHandlerTransition("on_rework");
        if (transitionTarget == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node: " + node.getId());
        }
        if (command.keepChanges() == null) {
            throw new ValidationException("keep_changes is required for rework");
        }
        boolean checkpointConfigured = isCheckpointEnabledForReworkTarget(run, transitionTarget);
        boolean requestedKeepChanges = Boolean.TRUE.equals(command.keepChanges());
        boolean keepChanges = checkpointConfigured ? requestedKeepChanges : true;
        String effectiveMode = keepChanges ? "keep" : "discard";

        String sessionPolicyRaw = trimToNull(command.sessionPolicy());
        ReworkSessionPolicy sessionPolicyEffective;
        boolean sharedSessionMode = run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION;
        if (!keepChanges) {
            sessionPolicyEffective = ReworkSessionPolicy.NEW_SESSION;
        } else if (sharedSessionMode) {
            if (sessionPolicyRaw != null) {
                ReworkSessionPolicy requested = parseSessionPolicy(sessionPolicyRaw);
                if (requested != ReworkSessionPolicy.RESUME_PREVIOUS_SESSION) {
                    throw new ValidationException(
                            "session_policy must be resume_previous_session when ai_session_mode=shared_run_session"
                    );
                }
            }
            sessionPolicyEffective = ReworkSessionPolicy.RESUME_PREVIOUS_SESSION;
        } else {
            if (sessionPolicyRaw == null) {
                throw new ValidationException("session_policy is required when keep_changes=true");
            }
            sessionPolicyEffective = parseSessionPolicy(sessionPolicyRaw);
            if (sessionPolicyEffective == ReworkSessionPolicy.RESUME_PREVIOUS_SESSION) {
                ensureResumeSessionExists(run, flowModel, transitionTarget);
            }
        }

        if (!keepChanges) {
            rollbackWorkspaceToCheckpoint(run, transitionTarget, gate.getId());
        }
        String reworkInstruction = trimToNull(command.instruction());
        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        GateInstanceEntity updatedGate = runtimeStepTxService.requestRework(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                identityPort.resolveActorId(user),
                effectiveMode,
                trimToNull(command.comment()),
                reworkInstruction,
                sessionPolicyRaw,
                sessionPolicyEffective.apiValue(),
                command.reviewedArtifactVersionIds()
        );
        Map<String, Object> reworkSummary = buildGateReworkStepSummary(
                node, gateExecution, keepChanges, sessionPolicyEffective.apiValue(),
                reworkInstruction, trimToNull(command.comment()));
        String reworkSummaryJson = toJson(reworkSummary);
        runtimeStepTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), reworkSummaryJson);
        applyTransition(run, null, updatedGate, transitionTarget, "on_rework");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    private List<String> validateHumanInputOutputs(
            RunEntity run,
            NodeExecutionEntity execution,
            List<HumanInputEditableArtifact> allowedArtifacts,
            Map<String, String> checksumBeforeEdit
    ) {
        List<String> errors = new ArrayList<>();
        for (HumanInputEditableArtifact artifact : allowedArtifacts) {
            if (!artifact.required()) {
                continue;
            }
            Path path = resolveProducedArtifactPath(run, execution, artifact.scope(), artifact.path());
            if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                errors.add("Required human_input artifact missing: " + artifact.path());
                continue;
            }
            if (isFileEmptyOrBlank(path)) {
                errors.add("Required human_input artifact is empty: " + artifact.path());
                continue;
            }
            String currentChecksum = fileChecksumOrNull(path);
            String previousChecksum = checksumBeforeEdit.get(
                    artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())
            );
            if (previousChecksum != null && previousChecksum.equals(currentChecksum)) {
                errors.add("Required human_input artifact was not modified: " + artifact.path());
            }
        }
        return errors;
    }

    private List<HumanInputEditableArtifact> resolveHumanInputEditableArtifacts(
            RunEntity run,
            NodeModel humanInputNode,
            NodeExecutionEntity execution
    ) {
        return humanInputArtifactResolver.resolve(run, humanInputNode, execution);
    }

    private boolean isProducedArtifactDeclared(NodeModel sourceNode, String artifactPath, String scope) {
        return artifactPathResolver.isProducedArtifactDeclared(sourceNode, artifactPath, scope);
    }

    private boolean isFileEmptyOrBlank(Path path) {
        try {
            if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                return true;
            }
            long size = workspacePort.size(path);
            if (size == 0) {
                return true;
            }
            if (size > 1_048_576) {
                return false;
            }
            String content = workspacePort.readString(path, StandardCharsets.UTF_8);
            return content.trim().isEmpty();
        } catch (IOException ex) {
            return true;
        }
    }

    private void applyTransition(
            RunEntity run,
            NodeExecutionEntity execution,
            GateInstanceEntity gate,
            String targetNodeId,
            String transitionLabel
    ) {
        if (targetNodeId == null || targetNodeId.isBlank()) {
            throw new ValidationException("Transition target is missing for " + transitionLabel);
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        requireNode(flowModel, targetNodeId);
        runtimeStepTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel
        );
    }

    private void rollbackWorkspaceToCheckpoint(RunEntity run, String reworkTargetNodeId, UUID gateId) {
        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), reworkTargetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "CHECKPOINT_NOT_FOUND_FOR_REWORK: execution not found for node " + reworkTargetNodeId
                ));

        String checkpointCommitSha = trimToNull(targetExecution.getCheckpointCommitSha());
        if (!targetExecution.isCheckpointEnabled() || checkpointCommitSha == null) {
            throw new ValidationException(
                    "CHECKPOINT_NOT_FOUND_FOR_REWORK: checkpoint is missing for node " + reworkTargetNodeId
            );
        }

        Path operationRoot = resolveRunScopeRoot(resolveRunWorkspaceRoot(run)).resolve(".runtime").resolve("rework-reset");
        Path workingDirectory = resolveProjectScopeRoot(resolveRunWorkspaceRoot(run));
        CommandResult resetResult;
        CommandResult cleanResult;
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            List.of("git", "reset", "--hard", checkpointCommitSha),
                            workingDirectory,
                            settingsService.getAiTimeoutSeconds(),
                            operationRoot.resolve("checkpoint_reset.stdout.log"),
                            operationRoot.resolve("checkpoint_reset.stderr.log"),
                            true
                    )
            );
            resetResult = new CommandResult(
                    result.exitCode(),
                    result.stdout(),
                    result.stderr(),
                    result.stdoutPath(),
                    result.stderrPath()
            );
            ProcessExecutionPort.ProcessExecutionResult clean = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            List.of("git", "clean", "-fd"),
                            workingDirectory,
                            settingsService.getAiTimeoutSeconds(),
                            operationRoot.resolve("checkpoint_clean.stdout.log"),
                            operationRoot.resolve("checkpoint_clean.stderr.log"),
                            true
                    )
            );
            cleanResult = new CommandResult(
                    clean.exitCode(),
                    clean.stdout(),
                    clean.stderr(),
                    clean.stdoutPath(),
                    clean.stderrPath()
            );
        } catch (IOException ex) {
            runtimeStepTxService.appendAudit(
                    run.getId(),
                    null,
                    gateId,
                    "checkpoint_reset_failed",
                    ActorType.SYSTEM,
                    "runtime",
                    mapOf(
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "error", ex.getMessage()
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git reset --hard failed for checkpoint " + checkpointCommitSha
            );
        }
        if (resetResult.exitCode() != 0) {
            runtimeStepTxService.appendAudit(
                    run.getId(),
                    null,
                    gateId,
                    "checkpoint_reset_failed",
                    ActorType.SYSTEM,
                    "runtime",
                    mapOf(
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "stdout", truncate(resetResult.stdout(), 4000),
                            "stderr", truncate(resetResult.stderr(), 4000)
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git reset --hard failed for checkpoint " + checkpointCommitSha
            );
        }
        if (cleanResult.exitCode() != 0) {
            runtimeStepTxService.appendAudit(
                    run.getId(),
                    null,
                    gateId,
                    "checkpoint_reset_failed",
                    ActorType.SYSTEM,
                    "runtime",
                    mapOf(
                            "phase", "clean",
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "stdout", truncate(cleanResult.stdout(), 4000),
                            "stderr", truncate(cleanResult.stderr(), 4000)
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git clean -fd failed after reset for checkpoint " + checkpointCommitSha
            );
        }

        runtimeStepTxService.appendAudit(
                run.getId(),
                null,
                gateId,
                "checkpoint_reset_applied",
                ActorType.SYSTEM,
                "runtime",
                mapOf(
                        "rework_target_node_id", reworkTargetNodeId,
                        "checkpoint_commit_sha", checkpointCommitSha,
                        "reset_stdout", truncate(resetResult.stdout(), 4000),
                        "reset_stderr", truncate(resetResult.stderr(), 4000),
                        "clean_stdout", truncate(cleanResult.stdout(), 4000),
                        "clean_stderr", truncate(cleanResult.stderr(), 4000)
                )
        );
    }

    private Map<String, Object> buildGateSubmitStepSummary(NodeModel node, NodeExecutionEntity execution, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", "on_submit");
        data.put("decision", "submit");
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_submitted_input"));
        return data;
    }

    private Map<String, Object> buildGateApproveStepSummary(NodeModel node, NodeExecutionEntity execution, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", "on_approve");
        data.put("decision", "approve");
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_approved"));
        return data;
    }

    private Map<String, Object> buildGateReworkStepSummary(
            NodeModel node, NodeExecutionEntity execution,
            boolean keepChanges, String sessionPolicy,
            String reworkInstruction, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", "on_rework");
        data.put("decision", "rework");
        data.put("keep_changes", keepChanges);
        data.put("session_policy", sessionPolicy);
        if (reworkInstruction != null) data.put("rework_instruction", reworkInstruction);
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_requested_rework"));
        return data;
    }

    private String toJson(Object value) {
        return jsonPayloads.toJson(value);
    }

    private boolean isCheckpointEnabledForReworkTarget(RunEntity run, String targetNodeId) {
        if (targetNodeId == null || targetNodeId.isBlank()) {
            return false;
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel targetNode = requireNode(flowModel, targetNodeId);
        String targetKind = normalizeNodeKind(targetNode);
        return Set.of("ai", "command").contains(targetKind) && Boolean.TRUE.equals(targetNode.getCheckpointBeforeRun());
    }

    private ReworkSessionPolicy parseSessionPolicy(String value) {
        try {
            return ReworkSessionPolicy.fromApiValue(value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    private void ensureResumeSessionExists(RunEntity run, FlowModel flowModel, String transitionTargetNodeId) {
        NodeModel transitionTarget = requireNode(flowModel, transitionTargetNodeId);
        if (!"ai".equals(normalizeNodeKind(transitionTarget))) {
            throw new ValidationException(
                    "session_policy=resume_previous_session is only available for AI rework targets"
            );
        }
        boolean sessionExists = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(run.getId(), transitionTargetNodeId)
                .map((nodeExecution) -> trimToNull(nodeExecution.getAgentSessionId()))
                .isPresent();
        if (!sessionExists) {
            throw new ValidationException(
                    "session_policy=resume_previous_session requested, but no previous AI session exists"
            );
        }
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

    private void validateSubmittedArtifact(SubmittedArtifact artifact) {
        if (artifact == null) {
            throw new ValidationException("artifact entry is required");
        }
        if (artifact.artifactKey() == null || artifact.artifactKey().isBlank()) {
            throw new ValidationException("artifact_key is required");
        }
        if (artifact.path() == null || artifact.path().isBlank()) {
            throw new ValidationException("path is required");
        }
        if (artifact.scope() == null || artifact.scope().isBlank()) {
            throw new ValidationException("scope is required");
        }
        if (artifact.contentBase64() == null || artifact.contentBase64().isBlank()) {
            throw new ValidationException("content_base64 is required");
        }
    }

    private void recordArtifactVersion(
            RunEntity run,
            String nodeId,
            String artifactKey,
            Path path,
            ArtifactScope scope,
            ArtifactKind kind,
            Integer explicitSizeBytes
    ) {
        long size = explicitSizeBytes == null ? fileSize(path) : explicitSizeBytes.longValue();
        runtimeStepTxService.recordArtifactVersion(
                run.getId(),
                nodeId,
                artifactKey,
                path.toString(),
                scope,
                kind,
                fileChecksumOrNull(path),
                size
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

    private GateInstanceEntity getGateEntity(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private Path resolveRunWorkspaceRoot(RunEntity run) {
        return runWorkspacePaths.resolveRunWorkspaceRoot(run);
    }

    private Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
        return runWorkspacePaths.resolveProjectScopeRoot(runWorkspaceRoot);
    }

    private Path resolveRunScopeRoot(Path runWorkspaceRoot) {
        return runWorkspacePaths.resolveRunScopeRoot(runWorkspaceRoot);
    }

    private Path resolveNodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        return runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
    }

    private Path resolveProducedArtifactPath(RunEntity run, NodeExecutionEntity execution, String scopeRaw, String fileName) {
        return artifactPathResolver.resolveProducedArtifactPath(run, execution, scopeRaw, fileName);
    }

    private Path resolveArtifactRefPath(RunEntity run, String sourceNodeId, String scopeRaw, String fileName) {
        return artifactPathResolver.resolveArtifactRefPath(run, sourceNodeId, scopeRaw, fileName);
    }

    private byte[] decodeBase64(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid content_base64");
        }
    }

    private String fileChecksumOrNull(Path path) {
        return workspaceFs.fileChecksumOrNull(path);
    }

    private long fileSize(Path path) {
        return workspaceFs.fileSize(path);
    }

    private void writeFile(Path path, byte[] bytes) {
        workspaceFs.writeFile(path, bytes);
    }

    private void createDirectories(Path path) {
        workspaceFs.createDirectories(path);
    }

    private ArtifactScope toArtifactScope(String scopeRaw) {
        return artifactPathResolver.toArtifactScope(scopeRaw);
    }

    private String defaultScope(String scopeRaw) {
        return artifactPathResolver.defaultScope(scopeRaw);
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = normalize(kind);
        if ("external_command".equals(normalized)) {
            return "command";
        }
        return normalized;
    }

    private String artifactKeyForPath(String path) {
        return artifactPathResolver.artifactKeyForPath(path);
    }

    private String artifactCompositeKey(String artifactKey, String path, String scope) {
        return String.join("::",
                trimToNull(artifactKey) == null ? "" : trimToNull(artifactKey),
                trimToNull(path) == null ? "" : trimToNull(path),
                defaultScope(scope)
        );
    }

    private String truncate(String value, int maxLength) {
        return TextUtil.truncate(value, maxLength);
    }

    private Map<String, Object> mapOf(Object... keyValues) {
        return jsonPayloads.mapOf(keyValues);
    }

    private String normalize(String value) {
        return TextUtil.normalize(value);
    }

    private String trimToNull(String value) {
        return TextUtil.trimToNull(value);
    }
}
