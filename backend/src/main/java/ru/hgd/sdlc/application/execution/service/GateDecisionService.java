package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class GateDecisionService {
    private static final String BENCHMARK_SYSTEM_USERNAME = "benchmark-system";

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateTxService gateTxService;
    private final RunStateTxService runStateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateSubmissionValidator gateSubmissionValidator;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateTransitionService gateTransitionService;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final HumanTakeoverService humanTakeoverService;
    private final RunWorkflowLockService runWorkflowLockService;

    public GateDecisionService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateTxService gateTxService,
            RunStateTxService runStateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            IdentityPort identityPort,
            JsonPayloads jsonPayloads,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateSubmissionValidator gateSubmissionValidator,
            GateDecisionPolicyService gateDecisionPolicyService,
            GateApproveCommitService gateApproveCommitService,
            GateTransitionService gateTransitionService,
            RevisitOrchestrationService revisitOrchestrationService,
            HumanTakeoverService humanTakeoverService,
            RunWorkflowLockService runWorkflowLockService
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateTxService = gateTxService;
        this.runStateTxService = runStateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.identityPort = identityPort;
        this.jsonPayloads = jsonPayloads;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateSubmissionValidator = gateSubmissionValidator;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.gateApproveCommitService = gateApproveCommitService;
        this.gateTransitionService = gateTransitionService;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.humanTakeoverService = humanTakeoverService;
        this.runWorkflowLockService = runWorkflowLockService;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user) {
        gateDecisionPolicyService.validateSubmitInputCommand(command);
        UUID runId = getGateEntity(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> submitInputLocked(gateId, command, user));
    }

    private GateActionResult submitInputLocked(UUID gateId, SubmitInputCommand command, User user) {
        GateContext ctx = loadGateContext(gateId, user,
                gate -> gateDecisionPolicyService.validateSubmitInputGateState(gate, command.expectedGateVersion()));
        requireRunWorkspaceNotCleared(ctx);

        if (!NodeKind.HUMAN_INPUT.equals(gateDecisionPolicyService.normalizeNodeKind(ctx.node()))) {
            throw new ValidationException("Current gate node is not human_input");
        }
        NodeExecutionEntity gateExecution = loadGateExecution(ctx.gate().getNodeExecutionId());

        List<String> validationErrors = gateSubmissionValidator.applyAndValidateHumanInputSubmission(
                ctx.run(), ctx.node(), gateExecution, command.artifacts());
        if (!validationErrors.isEmpty()) {
            gateTxService.markGateValidationFailed(ctx.run().getId(), ctx.gate().getId(),
                    ctx.gate().getNodeExecutionId(), TextUtil.trimToNull(command.comment()), validationErrors);
            throw new UnprocessableEntityException(validationErrors.getFirst());
        }

        auditTxService.appendAudit(ctx.run().getId(), ctx.gate().getNodeExecutionId(), ctx.gate().getId(),
                AuditEvent.GATE_INPUT_SUBMITTED, ActorType.HUMAN, identityPort.resolveActorId(user),
                jsonPayloads.mapOf("comment", TextUtil.trimToNull(command.comment())));
        GateInstanceEntity updatedGate = gateTxService.submitGateInput(ctx.run().getId(), ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(), TextUtil.trimToNull(command.comment()));
        var summary = gateStepSummaryBuilder.buildGateSubmitStepSummary(
                ctx.node(), gateExecution, TextUtil.trimToNull(command.comment()));
        return finalizeGateDecision(ctx, updatedGate, summary,
                ctx.node().getHandlerTransition(TransitionName.ON_SUBMIT), TransitionName.ON_SUBMIT);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user) {
        gateDecisionPolicyService.validateApproveCommand(command);
        UUID runId = getGateEntity(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> approveGateLocked(gateId, command, user));
    }

    private GateActionResult approveGateLocked(UUID gateId, ApproveGateCommand command, User user) {
        GateContext ctx = loadGateContext(gateId, user,
                gate -> gateDecisionPolicyService.validateApproveGateState(gate, command.expectedGateVersion()));
        requireRunWorkspaceNotCleared(ctx);
        enforceBenchmarkGateManualDecisionAllowed(ctx.run(), user);

        NodeExecutionEntity gateExecution = loadGateExecution(ctx.gate().getNodeExecutionId());
        String transitionTarget = ctx.node().getHandlerTransition(TransitionName.ON_APPROVE);
        gateTransitionService.validateTransition(ctx.run(), transitionTarget, TransitionName.ON_APPROVE);
        List<GateApproveCommitService.RepositoryCommitResult> approveCommits = gateApproveCommitService.commitApproveRepositories(
                ctx.run(),
                ctx.gate(),
                command.comment(),
                user == null ? null : user.getUsername()
        );
        String approveCommitSha = approveCommits.stream()
                .filter(result -> TextUtil.trimToNull(result.commitSha()) != null)
                .map(GateApproveCommitService.RepositoryCommitResult::commitSha)
                .findFirst()
                .orElse(null);
        Map<String, Object> approveCommitAuditPayload = jsonPayloads.mapOf(
                "commit_sha", approveCommitSha,
                "repositories", approveCommits.stream()
                        .map(result -> jsonPayloads.mapOf(
                                "alias", result.alias(),
                                "status", result.status(),
                                "commit_sha", result.commitSha()
                        ))
                        .toList()
        );
        var summary = gateStepSummaryBuilder.buildGateApproveStepSummary(
                ctx.node(), gateExecution, TextUtil.trimToNull(command.comment()));
        return runStateTxService.approveGateDecision(new RunStateTxService.GateApprovalTransitionCommand(
                ctx.run().getId(),
                ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getNodeId(),
                command.expectedGateVersion(),
                ctx.gate().getStatus(),
                ctx.gate().getGateKind(),
                ctx.run().getResourceVersion(),
                gateExecution.getResourceVersion(),
                gateExecution.getNodeKind(),
                identityPort.resolveActorId(user),
                TextUtil.trimToNull(command.comment()),
                command.reviewedArtifactVersionIds(),
                approveCommitAuditPayload,
                jsonPayloads.toJson(summary),
                transitionTarget
        ));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user) {
        gateDecisionPolicyService.validateReworkCommand(command);
        UUID runId = getGateEntity(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> requestReworkLocked(gateId, command, user));
    }

    private GateActionResult requestReworkLocked(UUID gateId, ReworkGateCommand command, User user) {
        GateContext ctx = loadGateContext(gateId, user,
                gate -> gateDecisionPolicyService.validateReworkGateState(gate, command.expectedGateVersion()));
        requireRunWorkspaceNotCleared(ctx);
        enforceBenchmarkGateManualDecisionAllowed(ctx.run(), user);

        String transitionTarget = ctx.node().getHandlerTransition(TransitionName.ON_REWORK);
        if (transitionTarget == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node: " + ctx.node().getId());
        }
        GateDecisionPolicyService.ReworkPlan reworkPlan = gateDecisionPolicyService.resolveReworkPlan(
                ctx.run(), ctx.flowModel(), transitionTarget, command);

        String reworkInstruction = TextUtil.trimToNull(command.instruction());
        NodeExecutionEntity gateExecution = loadGateExecution(ctx.gate().getNodeExecutionId());
        var summary = gateStepSummaryBuilder.buildGateReworkStepSummary(ctx.node(), gateExecution,
                reworkPlan.keepChanges(), reworkPlan.sessionPolicyEffective().apiValue(),
                reworkInstruction, TextUtil.trimToNull(command.comment()));
        RevisitDecision decision = new RevisitDecision(
                ctx.gate().getNodeId(),
                TransitionName.ON_REWORK,
                transitionTarget,
                reworkPlan.keepChanges(),
                reworkPlan.sessionPolicyEffective(),
                reworkInstruction,
                TextUtil.trimToNull(command.comment())
        );
        revisitOrchestrationService.revisitGateRework(
                ctx.run(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getId(),
                decision,
                identityPort.resolveActorId(user),
                reworkPlan.effectiveMode(),
                reworkPlan.sessionPolicyRequested(),
                command.reviewedArtifactVersionIds(),
                jsonPayloads.toJson(summary),
                command.expectedGateVersion(),
                ctx.gate().getStatus(),
                ctx.gate().getGateKind(),
                ctx.run().getResourceVersion(),
                gateExecution.getResourceVersion(),
                gateExecution.getNodeKind()
        );
        return new GateActionResult(getGateEntity(ctx.gate().getId()), getRunEntity(ctx.run().getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user) {
        gateDecisionPolicyService.validateStartTakeoverCommand(command);
        return humanTakeoverService.startTakeover(gateId, command, user);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user) {
        gateDecisionPolicyService.validateCompleteTakeoverCommand(command);
        return humanTakeoverService.completeTakeover(gateId, command, user);
    }

    // --- template helpers ---

    private GateContext loadGateContext(UUID gateId, User user, Consumer<GateInstanceEntity> stateValidator) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        stateValidator.accept(gate);
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateDecisionPolicyService.enforceGateRole(node, user);
        return new GateContext(gate, run, flowModel, node);
    }

    private NodeExecutionEntity loadGateExecution(UUID nodeExecutionId) {
        return nodeExecutionRepository.findById(nodeExecutionId)
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + nodeExecutionId));
    }

    private GateActionResult finalizeGateDecision(
            GateContext ctx,
            GateInstanceEntity updatedGate,
            Object summary,
            String transitionNodeId,
            String transitionName
    ) {
        nodeExecutionTxService.markNodeExecutionSucceeded(
                ctx.run().getId(), ctx.gate().getNodeExecutionId(), ctx.gate().getNodeId(),
                jsonPayloads.toJson(summary));
        gateTransitionService.applyTransition(ctx.run(), null, updatedGate, transitionNodeId, transitionName);
        return new GateActionResult(updatedGate, getRunEntity(ctx.run().getId()));
    }

    private record GateContext(
            GateInstanceEntity gate, RunEntity run, FlowModel flowModel, NodeModel node) {}

    private void enforceBenchmarkGateManualDecisionAllowed(RunEntity run, User user) {
        String flowCanonicalName = run == null ? null : TextUtil.trimToNull(run.getFlowCanonicalName());
        if (flowCanonicalName == null || !flowCanonicalName.startsWith("benchmark:")) {
            return;
        }
        String actorUsername = user == null ? null : TextUtil.trimToNull(user.getUsername());
        if (BENCHMARK_SYSTEM_USERNAME.equals(actorUsername)) {
            return;
        }
        throw new ForbiddenException("Benchmark gates must be resolved from Benchmark Lab");
    }

    private GateInstanceEntity getGateEntity(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    // у очищенного рана продолжение по гейту молча переклонировало бы воркспейс с базовой
    // ветки — решение принималось бы без наработок рана; запрещаем с явной причиной
    private void requireRunWorkspaceNotCleared(GateContext ctx) {
        if (ctx.run().getClearedAt() != null) {
            throw new ConflictException(
                    "Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
    }
}
