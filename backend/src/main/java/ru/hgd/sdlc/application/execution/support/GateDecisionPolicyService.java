package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@Component
public class GateDecisionPolicyService {

    private static final List<String> DEFAULT_GATE_ALLOWED_ROLES = List.of(Role.TEAM_MEMBER.name());

    private final ObjectMapper objectMapper;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;

    public GateDecisionPolicyService(
            ObjectMapper objectMapper,
            ExecutionNodeExecutionRepository nodeExecutionRepository
    ) {
        this.objectMapper = objectMapper;
        this.nodeExecutionRepository = nodeExecutionRepository;
    }

    public FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    public NodeModel requireNode(FlowModel flowModel, String nodeId) {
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

    public String normalizeNodeKind(NodeModel node) {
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

    public void enforceGateRole(NodeModel node, User user) {
        if (isPlatformOperator(user)) {
            return;
        }
        List<String> allowedRoles = resolveAllowedRoles(node);
        if (user == null || !user.hasAnyRoleName(allowedRoles)) {
            throw new ForbiddenException("Actor role is not allowed for this gate");
        }
    }

    public ReworkPlan resolveReworkPlan(
            RunEntity run,
            FlowModel flowModel,
            String transitionTarget,
            ReworkGateCommand command
    ) {
        if (transitionTarget == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node");
        }
        if (command.keepChanges() == null) {
            throw new ValidationException("keep_changes is required for rework");
        }

        boolean keepChanges = Boolean.TRUE.equals(command.keepChanges());
        String effectiveMode = keepChanges ? "keep" : "discard";
        String codingAgent = TextUtil.normalize(flowModel.getCodingAgent());
        boolean codexAgent = "codex".equals(codingAgent);

        String sessionPolicyRaw = TextUtil.trimToNull(command.sessionPolicy());
        ReworkSessionPolicy sessionPolicyEffective;
        boolean sharedSessionMode = run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION;
        if (sharedSessionMode) {
            if (codexAgent) {
                throw new ValidationException("shared_run_session is not supported for codex; use isolated_attempt_sessions");
            }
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
                throw new ValidationException("session_policy is required");
            }
            sessionPolicyEffective = parseSessionPolicy(sessionPolicyRaw);
            if (sessionPolicyEffective == ReworkSessionPolicy.RESUME_PREVIOUS_SESSION) {
                ensureResumeSessionExists(run, flowModel, transitionTarget, codexAgent);
            }
        }

        return new ReworkPlan(keepChanges, effectiveMode, sessionPolicyRaw, sessionPolicyEffective);
    }

    public void validateSubmitInputCommand(SubmitInputCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
        if (command.artifacts() == null || command.artifacts().isEmpty()) {
            throw new ValidationException("artifacts are required");
        }
    }

    public void validateSubmitInputGateState(GateInstanceEntity gate, Long expectedVersion) {
        if (gate.getGateKind() != GateKind.HUMAN_INPUT) {
            throw new ValidationException("Gate is not human_input");
        }
        if (gate.getResourceVersion() != expectedVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (gate.getStatus() != GateStatus.AWAITING_INPUT && gate.getStatus() != GateStatus.FAILED_VALIDATION) {
            throw new ConflictException("Gate is not accepting input");
        }
    }

    public void validateApproveCommand(ApproveGateCommand command) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
    }

    public void validateApproveGateState(GateInstanceEntity gate, Long expectedVersion) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Gate is not human_approval");
        }
        if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (gate.getResourceVersion() != expectedVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
    }

    public void validateReworkCommand(ReworkGateCommand command) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
    }

    public void validateReworkGateState(GateInstanceEntity gate, Long expectedVersion) {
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
        if (gate.getResourceVersion() != expectedVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
    }

    public void validateStartTakeoverCommand(StartTakeoverCommand command) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
        String takeoverMode = TextUtil.trimToNull(command.takeoverMode());
        if (takeoverMode == null) {
            throw new ValidationException("takeover_mode is required");
        }
        if (!"local".equals(takeoverMode) && !"ide".equals(takeoverMode)) {
            throw new ValidationException("takeover_mode must be one of: local, ide");
        }
    }

    public void validateStartTakeoverGateState(GateInstanceEntity gate, Long expectedVersion) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Gate is not human_approval");
        }
        if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (gate.getResourceVersion() != expectedVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
    }

    public void validateCompleteTakeoverCommand(CompleteTakeoverCommand command) {
        if (command == null || command.expectedGateVersion() == null) {
            throw new ValidationException("expected_gate_version is required");
        }
    }

    public void validateCompleteTakeoverGateState(GateInstanceEntity gate, Long expectedVersion) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Gate is not human_approval");
        }
        if (gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) {
            throw new ConflictException("Gate is not in takeover");
        }
        if (gate.getResourceVersion() != expectedVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
    }

    private ReworkSessionPolicy parseSessionPolicy(String value) {
        try {
            return ReworkSessionPolicy.fromApiValue(value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    private void ensureResumeSessionExists(RunEntity run, FlowModel flowModel, String transitionTargetNodeId, boolean codexAgent) {
        NodeModel transitionTarget = requireNode(flowModel, transitionTargetNodeId);
        if (!NodeKind.AI.equals(normalizeNodeKind(transitionTarget))) {
            throw new ValidationException(
                    "session_policy=resume_previous_session is only available for AI rework targets"
            );
        }
        if (codexAgent) {
            return;
        }
        boolean sessionExists = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
                        run.getId(),
                        transitionTargetNodeId,
                        NodeExecutionStatus.SUCCEEDED
                )
                .map(nodeExecution -> TextUtil.trimToNull(nodeExecution.getAgentSessionId()))
                .isPresent();
        if (!sessionExists) {
            throw new ValidationException(
                    "session_policy=resume_previous_session requested, but no previous AI session exists"
            );
        }
    }

    private List<String> resolveAllowedRoles(NodeModel node) {
        List<String> configured = node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles();
        List<String> normalized = configured.stream()
                .filter(role -> role != null && !role.isBlank())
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

    public record ReworkPlan(
            boolean keepChanges,
            String effectiveMode,
            String sessionPolicyRequested,
            ReworkSessionPolicy sessionPolicyEffective
    ) {
    }
}
