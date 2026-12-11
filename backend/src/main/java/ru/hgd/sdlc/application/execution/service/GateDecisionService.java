package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Objects;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class GateDecisionService {

    private final HumanApprovalContract approvalContract;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final GateTxService gateTxService;
    private final RunStateTxService runStateTxService;
    private final IdentityPort identityPort;
    private final JsonPayloads jsonPayloads;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateSubmissionValidator gateSubmissionValidator;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateCommitIdentityResolver gateCommitIdentityResolver;
    private final GateTransitionService gateTransitionService;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final HumanTakeoverService humanTakeoverService;
    private final RunWorkflowLockService runWorkflowLockService;
    private final BenchGatePolicyService benchGatePolicyService;
    private final GateReviewPolicyService gateReviewPolicyService;
    private final GateReviewOutcomeTxService reviewOutcomeTxService;
    private final GateReviewCommentRepository reviewComments;
    private final GateReviewDiscussionSnapshot discussionSnapshot;
    private final GateReworkInstructionService reworkInstructions;
    private final GateReviewRequestReceiptService reviewReceipts;
    private final org.springframework.context.ApplicationEventPublisher events;

    public GateDecisionService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            GateTxService gateTxService,
            RunStateTxService runStateTxService,
            IdentityPort identityPort,
            JsonPayloads jsonPayloads,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateSubmissionValidator gateSubmissionValidator,
            GateDecisionPolicyService gateDecisionPolicyService,
            GateApproveCommitService gateApproveCommitService,
            GateCommitIdentityResolver gateCommitIdentityResolver,
            GateTransitionService gateTransitionService,
            RevisitOrchestrationService revisitOrchestrationService,
            HumanTakeoverService humanTakeoverService,
            RunWorkflowLockService runWorkflowLockService,
            BenchGatePolicyService benchGatePolicyService,
            GateReviewPolicyService gateReviewPolicyService,
            GateReviewOutcomeTxService reviewOutcomeTxService,
            GateReviewCommentRepository reviewComments,
            GateReworkInstructionService reworkInstructions,
            GateReviewRequestReceiptService reviewReceipts,
            org.springframework.context.ApplicationEventPublisher events,
            HumanApprovalContract approvalContract,
            GateReviewDiscussionSnapshot discussionSnapshot
    ) {
        this.approvalContract = approvalContract;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.gateTxService = gateTxService;
        this.runStateTxService = runStateTxService;
        this.identityPort = identityPort;
        this.jsonPayloads = jsonPayloads;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateSubmissionValidator = gateSubmissionValidator;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.gateApproveCommitService = gateApproveCommitService;
        this.gateCommitIdentityResolver = gateCommitIdentityResolver;
        this.gateTransitionService = gateTransitionService;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.humanTakeoverService = humanTakeoverService;
        this.runWorkflowLockService = runWorkflowLockService;
        this.benchGatePolicyService = benchGatePolicyService;
        this.gateReviewPolicyService = gateReviewPolicyService;
        this.reviewOutcomeTxService = reviewOutcomeTxService;
        this.reviewComments = reviewComments;
        this.discussionSnapshot = discussionSnapshot;
        this.reworkInstructions = reworkInstructions;
        this.reviewReceipts = reviewReceipts;
        this.events = events;
    }

    private OwnedGateAdmission ownedGateAdmission;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnedGateAdmission(OwnedGateAdmission ownedGateAdmission) {
        this.ownedGateAdmission = ownedGateAdmission;
    }

    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedInput(UUID gateId,
            SubmitInputCommand command, String key, User user) {
        return Optional.ofNullable(ownedGateAdmission)
                .map(admission -> admission.acceptInput(gateId, command, key, user));
    }

    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedApproval(UUID gateId,
            ApproveGateCommand command, String key, User user) {
        return Optional.ofNullable(ownedGateAdmission)
                .map(admission -> admission.acceptApproval(gateId, command, key, user));
    }

    public Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedRework(UUID gateId,
            ReworkGateCommand command, String key, User user) {
        if (ownedGateAdmission == null) return Optional.empty();
        var kind = getGateEntity(gateId).getGateKind();
        if (kind != GateKind.HUMAN_APPROVAL && kind != GateKind.HUMAN_INPUT) return Optional.empty();
        return Optional.of(ownedGateAdmission.acceptRework(gateId, kind, command, key, user));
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
        String transitionTarget = ctx.node().getHandlerTransition(TransitionName.ON_SUBMIT);
        gateTransitionService.validateTransition(ctx.run(), transitionTarget, TransitionName.ON_SUBMIT);

        List<String> validationErrors = gateSubmissionValidator.applyAndValidateHumanInputSubmission(
                ctx.run(), ctx.node(), gateExecution, command.artifacts());
        if (!validationErrors.isEmpty()) {
            gateTxService.markGateValidationFailed(ctx.run().getId(), ctx.gate().getId(),
                    ctx.gate().getNodeExecutionId(), TextUtil.trimToNull(command.comment()), validationErrors);
            throw new UnprocessableEntityException(validationErrors.getFirst());
        }

        var summary = gateStepSummaryBuilder.buildGateSubmitStepSummary(
                ctx.node(), gateExecution, TextUtil.trimToNull(command.comment()));
        return runStateTxService.submitGateInputDecision(new RunStateTxService.GateInputTransitionCommand(
                ctx.run().getId(), ctx.gate().getId(), ctx.gate().getNodeExecutionId(), ctx.gate().getNodeId(),
                command.expectedGateVersion(), ctx.gate().getStatus(), ctx.run().getResourceVersion(),
                gateExecution.getResourceVersion(), identityPort.resolveActorId(user),
                TextUtil.trimToNull(command.comment()), jsonPayloads.toJson(summary), transitionTarget
        ));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user) {
        gateDecisionPolicyService.validateApproveCommand(command);
        UUID runId = getGateEntity(gateId).getRunId();
        if (benchGatePolicyService.isSystemDecision(getRunEntity(runId), user)) {
            UUID key = UUID.nameUUIDFromBytes(("benchmark-approve:" + gateId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return runWorkflowLockService.withLock(runId, () -> {
                var current = getGateEntity(gateId);
                // A stale dispatcher tick must not replay a closed receipt and dispatch the next step twice.
                if (current.getStatus() != GateStatus.AWAITING_ASSIGNEE_DECISION) {
                    throw new ConflictException("Benchmark gate is no longer awaiting approval");
                }
                var pending = readIntent(current);
                // Reservation advances the gate version. A later tick must keep the receipt's original body.
                var effective = pending != null && pending.verdict() == GateReviewVerdict.APPROVE
                        && pending.execution().actorType() == ActorType.SYSTEM
                        && BenchGatePolicyService.SYSTEM_USERNAME.equals(pending.execution().actorId())
                        ? jsonPayloads.parse(pending.commandJson(), ApproveGateCommand.class) : command;
                return approveGate(gateId, effective, key, user);
            });
        }
        return runWorkflowLockService.withLock(runId, () -> approveGateLocked(gateId, command, user));
    }

    private GateActionResult approveGateLocked(UUID gateId, ApproveGateCommand command, User user) {
        GateContext ctx = loadGateContext(gateId, user,
                gate -> gateDecisionPolicyService.validateApproveGateState(gate, command.expectedGateVersion()));
        var actor = directExecution(ctx.run(), user);
        return executeApprove(ctx, command, actor,
                gateCommitIdentityResolver.resolve(ctx.run().getProjectId(), approvalLogin(actor)));
    }

    private GateActionResult executeApprove(GateContext ctx, ApproveGateCommand command, GateDecisionExecution actor,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity) {
        requireRunWorkspaceNotCleared(ctx);
        requireCurrentExecution(ctx);
        NodeExecutionEntity gateExecution = loadGateExecution(ctx.gate().getNodeExecutionId());
        return runStateTxService.approveGateDecision(prepareApproval(ctx.run(), ctx.gate(), ctx.node(), gateExecution,
                command, actor, approvalIdentity, null), actor);
    }

    GateApprovalTransitionCommand prepareApproval(RunEntity run, GateInstanceEntity gate, NodeModel node,
            NodeExecutionEntity gateExecution, ApproveGateCommand command, GateDecisionExecution actor,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity, GateApproveCommitService.AcceptedReview review) {
        String transitionTarget = node.getHandlerTransition(TransitionName.ON_APPROVE);
        gateTransitionService.validateTransition(run, transitionTarget, TransitionName.ON_APPROVE);
        String approverUsername = approvalLogin(actor);
        String commitActor = approverUsername == null ? actor.actorId() : approverUsername;
        var approveCommits = review == null
                ? gateApproveCommitService.commitApproveRepositories(run, gate, command.comment(), commitActor, approvalIdentity)
                : gateApproveCommitService.commitApproveRepositories(run, gate, command.comment(), commitActor, approvalIdentity, review);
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
                node, gateExecution, TextUtil.trimToNull(command.comment()));
        actor.appendAudit(summary);
        if (actor.actorType() == ActorType.SYSTEM) summary.put("actions", List.of("system_approved"));
        return new GateApprovalTransitionCommand(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                command.expectedGateVersion(),
                gate.getStatus(),
                gate.getGateKind(),
                run.getResourceVersion(),
                gateExecution.getResourceVersion(),
                gateExecution.getNodeKind(),
                actor.actorId(),
                TextUtil.trimToNull(command.comment()),
                command.reviewedArtifactVersionIds(),
                approveCommitAuditPayload,
                jsonPayloads.toJson(summary),
                transitionTarget
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user) {
        gateDecisionPolicyService.validateReworkCommand(command);
        UUID runId = getGateEntity(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> requestReworkLocked(gateId, command, user));
    }

    private GateActionResult requestReworkLocked(UUID gateId, ReworkGateCommand command, User user) {
        var gate = getGateEntity(gateId);
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            return runStateTxService.withInputGateLock(gate.getRunId(), gateId,
                    () -> executeDirectRework(gateId, command, user));
        }
        return executeDirectRework(gateId, command, user);
    }

    private GateActionResult executeDirectRework(UUID gateId, ReworkGateCommand command, User user) {
        GateContext ctx = loadGateContext(gateId, user,
                gate -> gateDecisionPolicyService.validateReworkGateState(gate, command.expectedGateVersion()));
        return executeRework(ctx, command, directExecution(ctx.run(), user));
    }

    private GateActionResult executeRework(GateContext ctx, ReworkGateCommand command, GateDecisionExecution actor) {
        var comments = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(ctx.gate().getId());
        gateDecisionPolicyService.requireKeepChangesForFileComments(command, comments);
        String instruction = reworkInstructions.build(ctx.gate(), command, actor, comments);
        return executeRework(ctx, command, actor, instruction, TextUtil.trimToNull(command.sessionPolicy()));
    }

    // One executor also accepts an already assembled instruction, for the durable reservation consumer.
    private GateActionResult executeRework(GateContext ctx, ReworkGateCommand command,
            GateDecisionExecution actor, String reworkInstruction, String sessionPolicyRequested) {
        requireRunWorkspaceNotCleared(ctx);
        requireCurrentExecution(ctx);
        var gateExecution = loadGateExecution(ctx.gate().getNodeExecutionId());
        var checkpoint = actor.receipt() == null ? null : readIntent(ctx.gate()).checkpoint();
        var transition = prepareRework(ctx.run(), ctx.gate(), ctx.node(), gateExecution, command, actor,
                reworkInstruction, sessionPolicyRequested, checkpoint, null);
        revisitOrchestrationService.commitGateRework(transition, actor);
        return new GateActionResult(getGateEntity(ctx.gate().getId()), getRunEntity(ctx.run().getId()));
    }

    GateReworkTransitionCommand prepareRework(RunEntity run, GateInstanceEntity gate, NodeModel node,
            NodeExecutionEntity execution, ReworkGateCommand command, GateDecisionExecution actor, String instruction,
            String sessionPolicyRequested, RevisitCheckpoint checkpoint,
            RevisitWorkspaceService.RevisitProgress progress) {
        String target = node.getHandlerTransition(TransitionName.ON_REWORK);
        if (target == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node: " + node.getId());
        }
        var plan = gateDecisionPolicyService.resolveReworkPlan(run, gateDecisionPolicyService.parseFlowSnapshot(run),
                target, command);
        var summary = gateStepSummaryBuilder.buildGateReworkStepSummary(node, execution,
                plan.keepChanges(), plan.sessionPolicyEffective().apiValue(), instruction, TextUtil.trimToNull(command.comment()));
        actor.appendAudit(summary);
        if (actor.actorType() == ActorType.SYSTEM) summary.put("actions", List.of("system_requested_rework"));
        var decision = new RevisitDecision(gate.getNodeId(), TransitionName.ON_REWORK, target, plan.keepChanges(),
                plan.sessionPolicyEffective(), instruction, TextUtil.trimToNull(command.comment()));
        return revisitOrchestrationService.prepareGateRework(run, gate.getNodeExecutionId(), gate.getId(), decision,
                actor.actorId(), plan.effectiveMode(), sessionPolicyRequested, command.reviewedArtifactVersionIds(),
                jsonPayloads.toJson(summary), command.expectedGateVersion(), gate.getStatus(), gate.getGateKind(),
                run.getResourceVersion(), execution.getResourceVersion(), execution.getNodeKind(), checkpoint, progress);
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

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult startOwnedTakeover(RunWork work, UUID gateId, StartTakeoverCommand command, User user) {
        gateDecisionPolicyService.validateStartTakeoverCommand(command);
        return humanTakeoverService.startOwnedTakeover(work, gateId, command, user);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult completeOwnedTakeover(RunWork work, UUID gateId, CompleteTakeoverCommand command, User user) {
        gateDecisionPolicyService.validateCompleteTakeoverCommand(command);
        return humanTakeoverService.completeOwnedTakeover(work, gateId, command, user);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult applyReviewOutcome(UUID gateId, UUID cycleId) {
        UUID runId = getGateEntity(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> {
            var existing = readIntent(getGateEntity(gateId));
            if (existing != null) {
                if (!Objects.equals(cycleId, existing.execution().cycleId())) throw new ConflictException("Another finalization owns this gate");
                return executeReserved(existing);
            }
            var outcome = reviewOutcomeTxService.prepare(gateId, cycleId);
            UUID key = UUID.nameUUIDFromBytes(("gate-review-outcome:" + cycleId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var reservation = reviewReceipts.reserveFinalization(gateId, "outcome", outcome.execution().initiatedByUserId(),
                    key, Map.of("cycle_id", cycleId), (receipt, flush) -> {
                        var guarded = reviewOutcomeTxService.prepareInTransaction(gateId, cycleId);
                        var gate = getGateEntity(gateId);
                        approvalContract.requireNoFinalizationIntent(gate);
                        var run = getRunEntity(runId);
                        var flow = gateDecisionPolicyService.parseFlowSnapshot(run);
                        var ctx = new GateContext(gate, run, flow, gateDecisionPolicyService.requireNode(flow, gate.getNodeId()));
                        return freezeIntent(ctx, guarded.verdict(), guarded.initialDecisionPayloadJson(),
                                guarded.execution().withReceipt(receipt), flush);
                    });
            return reservation.completed() != null ? reservation.completed() : executeReserved(reservation.intent());
        });
    }

    /** Explicit key boundary used by approval REST integration; the existing command body is unchanged. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult approveGate(UUID gateId, ApproveGateCommand command, UUID key, User user) {
        gateDecisionPolicyService.validateApproveCommand(command);
        return reserveDirect(gateId, command, key, user, GateReviewVerdict.APPROVE);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult requestRework(UUID gateId, ReworkGateCommand command, UUID key, User user) {
        gateDecisionPolicyService.validateReworkCommand(command);
        return reserveDirect(gateId, command, key, user, GateReviewVerdict.REWORK);
    }

    private GateActionResult reserveDirect(UUID gateId, Object command, UUID key, User user, GateReviewVerdict verdict) {
        var gate = getGateEntity(gateId);
        requireFinalizationAccess(gate.getRunId(), user);
        return runWorkflowLockService.withLock(gate.getRunId(), () -> {
            requireFinalizationAccess(gate.getRunId(), user);
            var reservation = reviewReceipts.reserveFinalization(gateId,
                    verdict == GateReviewVerdict.APPROVE ? "approve" : "rework", user.getId(), key, command,
                    (receipt, flush) -> {
                        var locked = gateInstanceRepository.findByIdForUpdate(gateId)
                                .orElseThrow(() -> new NotFoundException("Gate not found"));
                        requireFinalizationAccess(locked.getRunId(), user);
                        // Completed receipts return before this callback; pending/fresh writes still honor the mode.
                        gateReviewPolicyService.requireHumanWriteAccess(getRunEntity(locked.getRunId()), user);
                        var existing = readIntent(locked);
                        if (existing != null) {
                            if (!Objects.equals(receipt, existing.execution().receipt())) throw new ConflictException("Another finalization owns this gate");
                            return existing;
                        }
                        var ctx = loadGateContext(gateId, user, candidate -> {
                            if (verdict == GateReviewVerdict.APPROVE) gateDecisionPolicyService.validateApproveGateState(candidate, ((ApproveGateCommand) command).expectedGateVersion());
                            else gateDecisionPolicyService.validateReworkGateState(candidate, ((ReworkGateCommand) command).expectedGateVersion());
                        });
                        if (verdict == GateReviewVerdict.REWORK) {
                            var rework = (ReworkGateCommand) command;
                            var discussion = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
                            if (rework.expectedDiscussionVersion() != null && rework.selectedMessageIds() == null) {
                                discussionSnapshot.requireVersion(gateId, discussion, rework.expectedDiscussionVersion());
                            }
                            gateDecisionPolicyService.requireKeepChangesForFileComments(rework, discussion);
                        }
                        approvalContract.requireNoFinalizationIntent(locked);
                        var attribution = directExecution(ctx.run(), user);
                        var actor = new GateDecisionExecution(attribution.actorType(), attribution.actorId(), null, null,
                                user.getId(), user.getUsername()).withReceipt(receipt);
                        return freezeIntent(ctx, verdict, jsonPayloads.toJson(command), actor, flush);
                    });
            return reservation.completed() != null ? reservation.completed() : executeReserved(reservation.intent());
        });
    }

    private void requireFinalizationAccess(UUID runId, User user) {
        var run = getRunEntity(runId);
        if (!benchGatePolicyService.isSystemDecision(run, user)) gateReviewPolicyService.requireMutationAccess(runId, user);
        if (user == null || user.getId() == null || user.getUsername() == null || user.getUsername().isBlank()) {
            throw new ValidationException("Explicit actor identity is required");
        }
    }

    private GateFinalizationIntent freezeIntent(GateContext ctx, GateReviewVerdict verdict,
            String commandJson, GateDecisionExecution actor, Runnable flush) {
        requireRunWorkspaceNotCleared(ctx);
        requireCurrentExecution(ctx);
        String route = verdict == GateReviewVerdict.APPROVE ? TransitionName.ON_APPROVE : TransitionName.ON_REWORK;
        gateTransitionService.validateTransition(ctx.run(), ctx.node().getHandlerTransition(route), route);
        var included = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(ctx.gate().getId());
        String reworkCommandJson = null;
        String instruction = null;
        RevisitCheckpoint checkpoint = null;
        if (verdict == GateReviewVerdict.REWORK) {
            // File comments can arrive after review starts. Keep the reviewed payload immutable,
            // but apply its rework with changes retained once those comments exist.
            var command = gateDecisionPolicyService.keepChangesForFileComments(
                    jsonPayloads.parse(commandJson, ReworkGateCommand.class), included);
            String target = ctx.node().getHandlerTransition(route);
            var plan = gateDecisionPolicyService.resolveReworkPlan(ctx.run(), ctx.flowModel(), target, command);
            reworkCommandJson = jsonPayloads.toJson(new ReworkGateCommand(command.expectedGateVersion(), command.comment(),
                    command.instruction(), plan.keepChanges(), plan.sessionPolicyEffective().apiValue(),
                    command.reviewedArtifactVersionIds(), command.reviewCommentsIncluded(), command.expectedDiscussionVersion()));
            if (actor.cycleId() == null && command.selectedMessageIds() != null) {
                var selected = reworkInstructions.freezeSelected(ctx.gate(), command, included);
                instruction = selected.instruction();
                included = selected.messages();
            } else {
                instruction = reworkInstructions.build(ctx.gate(), command, actor, included);
            }
            checkpoint = revisitOrchestrationService.freezeRework(ctx.run(), target, plan.keepChanges());
        }
        var approvalIdentity = verdict == GateReviewVerdict.APPROVE
                ? gateCommitIdentityResolver.resolve(ctx.run().getProjectId(), approvalLogin(actor)) : null;
        var intent = new GateFinalizationIntent(ctx.gate().getId(), ctx.gate().getStatus(), verdict, commandJson,
                reworkCommandJson, instruction,
                included.stream().map(ru.hgd.sdlc.domain.execution.GateReviewCommentEntity::getId).toList(), actor,
                ctx.run().getResourceVersion(), loadGateExecution(ctx.gate().getNodeExecutionId()).getResourceVersion(), checkpoint, java.time.Instant.now(), approvalIdentity);
        var payload = jsonPayloads.parseMap(ctx.gate().getPayloadJson());
        payload.put(GateFinalizationIntent.PAYLOAD_KEY, intent);
        ctx.gate().setPayloadJson(jsonPayloads.toJson(payload));
        gateInstanceRepository.save(ctx.gate());
        flush.run();
        return intent;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult recoverFinalization(UUID gateId) {
        var gate = getGateEntity(gateId);
        return runWorkflowLockService.withLock(gate.getRunId(), () -> {
            var intent = readIntent(getGateEntity(gateId));
            if (intent == null) throw new ConflictException("Finalization intent is missing");
            return executeReserved(intent, true);
        });
    }

    private GateActionResult executeReserved(GateFinalizationIntent intent) {
        return executeReserved(intent, false);
    }

    private GateActionResult executeReserved(GateFinalizationIntent intent, boolean recovering) {
        var completed = reviewReceipts.completedFinalization(intent.execution().receipt());
        if (completed != null) return completed;
        var gate = getGateEntity(intent.gateId());
        var run = getRunEntity(gate.getRunId());
        // Run versions also change for ACP telemetry. Resume against the guarded gate/execution
        // context; the final transition still checks the freshly loaded run version and @Version.
        if (gate.getStatus() != intent.originPhase()
                || loadGateExecution(gate.getNodeExecutionId()).getResourceVersion() != intent.nodeExecutionVersion()
                || !Objects.equals(intent, readIntent(gate))) throw new ConflictException("Reserved gate context changed");
        var flow = gateDecisionPolicyService.parseFlowSnapshot(run);
        var ctx = new GateContext(gate, run, flow, gateDecisionPolicyService.requireNode(flow, gate.getNodeId()));
        requireCurrentExecution(ctx);
        requireRunWorkspaceNotCleared(ctx);
        if (intent.execution().cycleId() != null) {
            var outcome = reviewOutcomeTxService.prepare(gate.getId(), intent.execution().cycleId());
            if (outcome.verdict() != intent.verdict()
                    || !Objects.equals(outcome.initialDecisionPayloadJson(), intent.commandJson())
                    || !Objects.equals(outcome.execution().withReceipt(intent.execution().receipt()), intent.execution())) {
                throw new ConflictException("Reserved review outcome changed before execution");
            }
        }
        GateActionResult result;
        if (intent.verdict() == GateReviewVerdict.APPROVE) {
            var initial = jsonPayloads.parse(intent.commandJson(), ApproveGateCommand.class);
            result = executeApprove(ctx, new ApproveGateCommand(gate.getResourceVersion(), initial.comment(),
                    initial.reviewedArtifactVersionIds()), intent.execution(),
                    intent.approvalIdentity() == null ? gateCommitIdentityResolver.resolveTechnical() : intent.approvalIdentity());
        } else {
            if (intent.reworkCommandJson() == null) {
                throw new ConflictException("Reserved rework is missing its effective command");
            }
            var initial = jsonPayloads.parse(intent.commandJson(), ReworkGateCommand.class);
            var effective = jsonPayloads.parse(intent.reworkCommandJson(), ReworkGateCommand.class);
            result = executeRework(ctx, new ReworkGateCommand(gate.getResourceVersion(), effective.comment(),
                    effective.instruction(), effective.keepChanges(), effective.sessionPolicy(),
                    effective.reviewedArtifactVersionIds(), effective.reviewCommentsIncluded()), intent.execution(),
                    intent.instruction(), TextUtil.trimToNull(initial.sessionPolicy()));
        }
        // Ordinary benchmark ticks dispatch themselves; recovery must continue the run after unlocking.
        // Completed receipt replays return above and never schedule execution again.
        if (recovering || !(intent.execution().actorType() == ActorType.SYSTEM
                && BenchGatePolicyService.SYSTEM_USERNAME.equals(intent.execution().actorId()))) {
            long callbackEpoch = result.run().getDebugContinuationEpoch();
            runWorkflowLockService.afterUnlock(() -> events.publishEvent(
                    new GateReviewFinalizationService.Finalized(result.run().getId(), callbackEpoch)));
        }
        return result;
    }

    private GateFinalizationIntent readIntent(GateInstanceEntity gate) {
        Object raw = jsonPayloads.parseMap(gate.getPayloadJson()).get(GateFinalizationIntent.PAYLOAD_KEY);
        return raw == null ? null : jsonPayloads.parse(jsonPayloads.toJson(raw), GateFinalizationIntent.class);
    }

    private GateDecisionExecution directExecution(RunEntity run, User user) {
        if (benchGatePolicyService.isSystemDecision(run, user)) {
            return new GateDecisionExecution(ActorType.SYSTEM, BenchGatePolicyService.SYSTEM_USERNAME,
                    null, null, null, null);
        }
        if (user == null || TextUtil.trimToNull(user.getUsername()) == null) {
            throw new ValidationException("Human approval username is required");
        }
        return new GateDecisionExecution(ActorType.HUMAN, identityPort.resolveActorId(user),
                null, null, user.getId(), user.getUsername());
    }

    private String approvalLogin(GateDecisionExecution actor) {
        if (actor.actorType() == ActorType.HUMAN || actor.cycleId() != null) {
            if (TextUtil.trimToNull(actor.initiatedByUsername()) == null) {
                throw new ValidationException("Human approval username is required");
            }
            return actor.initiatedByUsername();
        }
        return null;
    }

    private void requireCurrentExecution(GateContext ctx) {
        gateDecisionPolicyService.requireCurrentExecution(ctx.run(), ctx.gate(),
                loadGateExecution(ctx.gate().getNodeExecutionId()));
    }

    // --- template helpers ---

    private GateContext loadGateContext(UUID gateId, User user, Consumer<GateInstanceEntity> stateValidator) {
        GateInstanceEntity gate = getGateEntity(gateId);
        RunEntity run = getRunEntity(gate.getRunId());
        // гейты BENCHMARK-рана: авто-аппрув диспетчера (суррогатный benchmark-system) либо человек при gates=MANUAL
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            benchGatePolicyService.enforceHumanInputAllowed(run, user);
        } else {
            benchGatePolicyService.enforceHumanDecisionAllowed(run, user);
        }
        stateValidator.accept(gate);
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            if (benchGatePolicyService.isSystemDecision(run, user)) {
                approvalContract.requireRun(run);
                approvalContract.requireGate(gate);
                HumanApprovalContract.requireApprovalContext(gate, run);
            } else {
                gateReviewPolicyService.requireAssigneeAction(gate, run, user);
            }
        } else {
            gateReviewPolicyService.requireInputAction(gate, run, node, user);
        }
        return new GateContext(gate, run, flowModel, node);
    }

    private NodeExecutionEntity loadGateExecution(UUID nodeExecutionId) {
        return nodeExecutionRepository.findById(nodeExecutionId)
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + nodeExecutionId));
    }

    private record GateContext(
            GateInstanceEntity gate, RunEntity run, FlowModel flowModel, NodeModel node) {}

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
