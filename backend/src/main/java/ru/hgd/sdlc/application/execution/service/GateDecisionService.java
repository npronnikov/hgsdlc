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
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;

import java.nio.file.Path;
import java.util.*;

@Service
public class GateDecisionService {
    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TECH_APPROVER.name());

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateTxService gateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspaceFs workspaceFs;
    private final ArtifactPathResolver artifactPathResolver;
    private final HumanInputArtifactResolver humanInputArtifactResolver;
    private final ObjectMapper objectMapper;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateCheckpointRollback gateCheckpointRollback;
    private final GateSubmissionValidator gateSubmissionValidator;

    public GateDecisionService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateTxService gateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            IdentityPort identityPort,
            JsonPayloads jsonPayloads,
            RunWorkspacePaths runWorkspacePaths,
            WorkspaceFs workspaceFs,
            ArtifactPathResolver artifactPathResolver,
            HumanInputArtifactResolver humanInputArtifactResolver,
            ObjectMapper objectMapper,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateCheckpointRollback gateCheckpointRollback,
            GateSubmissionValidator gateSubmissionValidator
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateTxService = gateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.identityPort = identityPort;
        this.jsonPayloads = jsonPayloads;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspaceFs = workspaceFs;
        this.artifactPathResolver = artifactPathResolver;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
        this.objectMapper = objectMapper;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateCheckpointRollback = gateCheckpointRollback;
        this.gateSubmissionValidator = gateSubmissionValidator;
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
        List<HumanInputEditableArtifact> allowedArtifacts = humanInputArtifactResolver.resolve(run, node, gateExecution);
        Map<String, HumanInputEditableArtifact> allowedByComposite = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            allowedByComposite.put(artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()), allowed);
        }
        if (allowedByComposite.isEmpty()) {
            throw new ValidationException("human_input has no modifiable artifacts in execution_context");
        }
        Map<String, String> checksumBeforeEdit = new LinkedHashMap<>();
        for (HumanInputEditableArtifact allowed : allowedArtifacts) {
            Path outputPath = artifactPathResolver.resolveProducedArtifactPath(run, gateExecution, allowed.scope(), allowed.path());
            checksumBeforeEdit.put(
                    artifactCompositeKey(allowed.artifactKey(), allowed.path(), allowed.scope()),
                    workspaceFs.fileChecksumOrNull(outputPath)
            );
        }

        for (SubmittedArtifact artifact : command.artifacts()) {
            gateSubmissionValidator.validateSubmittedArtifact(artifact);
            HumanInputEditableArtifact expected = allowedByComposite.get(
                    artifactCompositeKey(artifact.artifactKey(), artifact.path(), artifact.scope())
            );
            if (expected == null) {
                throw new ValidationException("Submitted artifact is not allowed for this human_input gate: "
                        + artifact.artifactKey() + " (" + artifact.path() + ")");
            }
            byte[] content = gateSubmissionValidator.decodeBase64(artifact.contentBase64());
            Path path = artifactPathResolver.resolveProducedArtifactPath(run, gateExecution, expected.scope(), expected.path());
            workspaceFs.writeFile(path, content);
            gateSubmissionValidator.recordArtifactVersion(
                    run,
                    gate.getNodeId(),
                    expected.artifactKey(),
                    path,
                    artifactPathResolver.toArtifactScope(expected.scope()),
                    ArtifactKind.HUMAN_INPUT,
                    content.length
            );
        }
        List<String> validationErrors = gateSubmissionValidator.validateHumanInputOutputs(run, gateExecution, allowedArtifacts, checksumBeforeEdit);
        if (!validationErrors.isEmpty()) {
            gateTxService.markGateValidationFailed(
                    run.getId(),
                    gate.getId(),
                    gate.getNodeExecutionId(),
                    TextUtil.trimToNull(command.comment()),
                    validationErrors
            );
            throw new UnprocessableEntityException(validationErrors.getFirst());
        }

        auditTxService.appendAudit(
                run.getId(),
                gate.getNodeExecutionId(),
                gate.getId(),
                "gate_input_submitted",
                ActorType.HUMAN,
                identityPort.resolveActorId(user),
                jsonPayloads.mapOf("comment", TextUtil.trimToNull(command.comment()))
        );
        GateInstanceEntity updatedGate = gateTxService.submitGateInput(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                TextUtil.trimToNull(command.comment())
        );
        Map<String, Object> submitSummary = gateStepSummaryBuilder.buildGateSubmitStepSummary(node, gateExecution, TextUtil.trimToNull(command.comment()));
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), jsonPayloads.toJson(submitSummary));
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
        GateInstanceEntity updatedGate = gateTxService.approveGate(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                identityPort.resolveActorId(user),
                TextUtil.trimToNull(command.comment()),
                command.reviewedArtifactVersionIds()
        );
        Map<String, Object> approveSummary = gateStepSummaryBuilder.buildGateApproveStepSummary(node, gateExecution, TextUtil.trimToNull(command.comment()));
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), jsonPayloads.toJson(approveSummary));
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

        String sessionPolicyRaw = TextUtil.trimToNull(command.sessionPolicy());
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
            gateCheckpointRollback.rollback(run, transitionTarget, gate.getId());
        }
        String reworkInstruction = TextUtil.trimToNull(command.instruction());
        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        GateInstanceEntity updatedGate = gateTxService.requestRework(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                identityPort.resolveActorId(user),
                effectiveMode,
                TextUtil.trimToNull(command.comment()),
                reworkInstruction,
                sessionPolicyRaw,
                sessionPolicyEffective.apiValue(),
                command.reviewedArtifactVersionIds()
        );
        Map<String, Object> reworkSummary = gateStepSummaryBuilder.buildGateReworkStepSummary(
                node, gateExecution, keepChanges, sessionPolicyEffective.apiValue(),
                reworkInstruction, TextUtil.trimToNull(command.comment()));
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), gate.getNodeExecutionId(), gate.getNodeId(), jsonPayloads.toJson(reworkSummary));
        applyTransition(run, null, updatedGate, transitionTarget, "on_rework");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    // ---- Private helpers ----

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
        runStateTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel
        );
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
                .map((nodeExecution) -> TextUtil.trimToNull(nodeExecution.getAgentSessionId()))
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

    private String artifactCompositeKey(String artifactKey, String path, String scope) {
        String key = TextUtil.trimToNull(artifactKey);
        String p = TextUtil.trimToNull(path);
        return String.join("::",
                key == null ? "" : key,
                p == null ? "" : p,
                artifactPathResolver.defaultScope(scope)
        );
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
        if ("external_command".equals(normalized)) {
            return "command";
        }
        return normalized;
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
}
