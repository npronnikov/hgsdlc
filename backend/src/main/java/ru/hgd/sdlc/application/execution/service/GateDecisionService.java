package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateCheckpointRollback;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.UUID;

@Service
public class GateDecisionService {

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateTxService gateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateCheckpointRollback gateCheckpointRollback;
    private final GateSubmissionValidator gateSubmissionValidator;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final GateTransitionService gateTransitionService;

    public GateDecisionService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateTxService gateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            IdentityPort identityPort,
            JsonPayloads jsonPayloads,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateCheckpointRollback gateCheckpointRollback,
            GateSubmissionValidator gateSubmissionValidator,
            GateDecisionPolicyService gateDecisionPolicyService,
            GateTransitionService gateTransitionService
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateTxService = gateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.identityPort = identityPort;
        this.jsonPayloads = jsonPayloads;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateCheckpointRollback = gateCheckpointRollback;
        this.gateSubmissionValidator = gateSubmissionValidator;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.gateTransitionService = gateTransitionService;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user) {
        gateDecisionPolicyService.validateSubmitInputCommand(command);

        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        gateDecisionPolicyService.validateSubmitInputGateState(gate, command.expectedGateVersion());

        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateDecisionPolicyService.enforceGateRole(node, user);
        if (!"human_input".equals(gateDecisionPolicyService.normalizeNodeKind(node))) {
            throw new ValidationException("Current gate node is not human_input");
        }

        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));

        List<String> validationErrors = gateSubmissionValidator.applyAndValidateHumanInputSubmission(
                run,
                node,
                gateExecution,
                command.artifacts()
        );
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
        var submitSummary = gateStepSummaryBuilder.buildGateSubmitStepSummary(
                node,
                gateExecution,
                TextUtil.trimToNull(command.comment())
        );
        nodeExecutionTxService.markNodeExecutionSucceeded(
                run.getId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                jsonPayloads.toJson(submitSummary)
        );
        gateTransitionService.applyTransition(run, null, updatedGate, node.getHandlerTransition("on_submit"), "on_submit");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user) {
        gateDecisionPolicyService.validateApproveCommand(command);

        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        gateDecisionPolicyService.validateApproveGateState(gate, command.expectedGateVersion());

        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateDecisionPolicyService.enforceGateRole(node, user);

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
        var approveSummary = gateStepSummaryBuilder.buildGateApproveStepSummary(
                node,
                gateExecution,
                TextUtil.trimToNull(command.comment())
        );
        nodeExecutionTxService.markNodeExecutionSucceeded(
                run.getId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                jsonPayloads.toJson(approveSummary)
        );
        gateTransitionService.applyTransition(run, null, updatedGate, node.getHandlerTransition("on_approve"), "on_approve");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user) {
        gateDecisionPolicyService.validateReworkCommand(command);

        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        gateDecisionPolicyService.validateReworkGateState(gate, command.expectedGateVersion());

        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateDecisionPolicyService.enforceGateRole(node, user);

        String transitionTarget = node.getHandlerTransition("on_rework");
        if (transitionTarget == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node: " + node.getId());
        }

        GateDecisionPolicyService.ReworkPlan reworkPlan = gateDecisionPolicyService.resolveReworkPlan(
                run,
                flowModel,
                transitionTarget,
                command
        );

        if (!reworkPlan.keepChanges()) {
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
                reworkPlan.effectiveMode(),
                TextUtil.trimToNull(command.comment()),
                reworkInstruction,
                reworkPlan.sessionPolicyRequested(),
                reworkPlan.sessionPolicyEffective().apiValue(),
                command.reviewedArtifactVersionIds()
        );
        var reworkSummary = gateStepSummaryBuilder.buildGateReworkStepSummary(
                node,
                gateExecution,
                reworkPlan.keepChanges(),
                reworkPlan.sessionPolicyEffective().apiValue(),
                reworkInstruction,
                TextUtil.trimToNull(command.comment())
        );
        nodeExecutionTxService.markNodeExecutionSucceeded(
                run.getId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                jsonPayloads.toJson(reworkSummary)
        );
        gateTransitionService.applyTransition(run, null, updatedGate, transitionTarget, "on_rework");
        return new GateActionResult(updatedGate, getRunEntity(run.getId()));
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
