package ru.hgd.sdlc.application.execution.service;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;

@Service
public class GateReviewQueryService implements ExecutionGateReviewUseCase {
    private final HumanApprovalContract approvalContract;
    private final OperationGateway operations;
    private final ExecutionGateInstanceRepository gates;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final GateReviewCommentRepository comments;
    private final GateReviewPolicyService policy;
    private final GateDecisionPolicyService decisions;
    private final JsonPayloads json;
    private final GateReviewService reviews;
    private final GateReviewCommentService commentService;
    private RunOwnerGateContext ownerGateContext;
    @Value("${hgsdlc.application.role:standalone}")
    private String applicationRole = "standalone";

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnerGateContext(RunOwnerGateContext ownerGateContext) {
        this.ownerGateContext = ownerGateContext;
    }
    private final GateReviewCommentResultAssembler commentResults;
    private final GateReviewDiscussionSnapshot discussionSnapshot;
    private final GateReviewStateResultAssembler stateResults;
    private final GateReviewRoleCandidates roleCandidates;
    private final ReviewDisplayNames displayNames;

    public GateReviewQueryService(ExecutionGateInstanceRepository gates, GateReviewCycleRepository cycles,
            GateReviewSlotRepository slots, GateReviewCommentRepository comments, GateReviewPolicyService policy,
            GateDecisionPolicyService decisions, JsonPayloads json, GateReviewService reviews,
            GateReviewCommentService commentService, GateReviewCommentResultAssembler commentResults,
            GateReviewStateResultAssembler stateResults, HumanApprovalContract approvalContract,
            GateReviewRoleCandidates roleCandidates, ReviewDisplayNames displayNames, OperationGateway operations,
            GateReviewDiscussionSnapshot discussionSnapshot) {
        this.operations = operations;
        this.discussionSnapshot = discussionSnapshot;
        this.approvalContract = approvalContract;
        this.gates = gates; this.cycles = cycles; this.slots = slots; this.comments = comments;
        this.policy = policy; this.decisions = decisions; this.json = json;
        this.reviews = reviews; this.commentService = commentService;
        this.commentResults = commentResults;
        this.stateResults = stateResults;
        this.roleCandidates = roleCandidates;
        this.displayNames = displayNames;
    }

    @Override
    @Transactional(readOnly = true)
    public void requireStartAccess(UUID gateId, User user) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        policy.requireMutationAccess(gate.getRunId(), user);
        policy.requireAssigneeAccess(gate, user);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireCommentAccess(UUID gateId, TeamRole requested, User user) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        commentService.requireCurrentDiscussionAccess(gate, requested, user);
    }

    @Override
    @Transactional(readOnly = true)
    public TeamRole requireReviewerRole(UUID gateId, TeamRole requested, User actor) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        return commentService.reviewerSlot(gate, requested, actor).getReviewerRole();
    }

    @Override
    @Transactional(readOnly = true)
    public GateReviewReadResult getReview(UUID gateId, User actor) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        return operations.read(() -> policy.requireReadAccess(gate.getRunId(), actor),
                run -> buildReview(gate, run, actor));
    }

    private GateReviewReadResult buildReview(GateInstanceEntity gate, RunEntity run, User actor) {
        UUID gateId = gate.getId();
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) throw new ValidationException("Review requires human_approval");
        var flow = decisions.parseFlowSnapshot(run);
        var node = decisions.requireNode(flow, gate.getNodeId());
        if (!"human_approval".equals(decisions.normalizeNodeKind(node))
                || !HumanApprovalContract.assignee(node).name().equals(gate.getAssigneeRole())) {
            throw new ValidationException("Approval gate does not match its launch snapshot");
        }
        var cycle = cycles.findByGateId(gateId).orElse(null);
        var allSlots = cycle == null ? List.<GateReviewSlotEntity>of() : slots.findByCycleId(cycle.getId());
        var role = TeamRole.valueOf(gate.getAssigneeRole());
        var assigneeRoles = HumanApprovalContract.assigneeRoles(node);
        var participantRoles = java.util.EnumSet.copyOf(assigneeRoles);
        HumanApprovalContract.reviewers(node).forEach(reviewer -> participantRoles.add(TeamRole.valueOf(reviewer)));
        var state = stateResults.snapshot(gate, cycle, allSlots);
        boolean assignee = allowed(() -> {
            policy.requireAssigneeAction(gate, run, actor);
            policy.requireReviewExecution(gate, run);
            return true;
        });
        boolean takeover = allowed(() -> { policy.requireTakeoverAction(gate, run, actor); return true; });
        String reworkTarget = node.getHandlerTransition(TransitionName.ON_REWORK);
        boolean reworkResumeAvailable = assignee && reworkTarget != null && allowed(() -> {
            decisions.requireReworkResumeAvailable(run, flow, reworkTarget);
            return true;
        });
        boolean start = assignee && gate.getStatus() == GateStatus.AWAITING_ASSIGNEE_DECISION
                && cycle == null && !HumanApprovalContract.reviewers(node).isEmpty()
                && allowed(() -> { policy.requireReviewExecution(gate, run); return true; });
        var reviewerSlot = allSlots.stream().filter(s -> allowed(() -> {
            policy.requireReviewerAction(gate, run, s, actor);
            return cycle.getStatus() == GateReviewCycleStatus.IN_PROGRESS
                    && (s.getStatus() == GateReviewSlotStatus.PENDING || s.getStatus() == GateReviewSlotStatus.IN_PROGRESS);
        })).findFirst().orElse(null);
        boolean discussion = allowed(() -> { policy.requireDiscussionAction(gate, run, allSlots, actor); return true; });
        var history = comments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
        GateReviewReadResult.FinalDecision finalDecision = null;
        if (gate.getStatus() == GateStatus.APPROVED || gate.getStatus() == GateStatus.REWORK_REQUESTED) {
            var payload = json.parseMap(gate.getPayloadJson());
            // Expose decision details only, never internal finalization reservations/checkpoints/receipts.
            payload.remove(HumanApprovalContract.KEY);
            payload.remove(GateFinalizationIntent.PAYLOAD_KEY);
            payload.remove("worker_commands");
            payload.remove(GateReviewCommentContextSnapshot.PAYLOAD_KEY);
            String actorType = (String) payload.get("decision_actor_type");
            String actorId = (String) payload.get("decision_actor_id");
            if (gate.getStatus() == GateStatus.APPROVED
                    && "approve_and_continue".equals(payload.get("takeover_completion_mode"))) {
                actorType = "HUMAN";
                actorId = (String) payload.get("takeover_completed_by");
            }
            finalDecision = new GateReviewReadResult.FinalDecision(gate.getStatus() == GateStatus.APPROVED
                    ? GateReviewVerdict.APPROVE : GateReviewVerdict.REWORK,
                    actorType, actorId,
                    gate.getClosedAt(), payload, displayNames.resolveActor(actorType, actorId));
        }
        return new GateReviewReadResult(new GateReviewReadResult.Gate(gateId, run.getId(), gate.getNodeId(),
                gate.getNodeExecutionId(), gate.getGateKind(), gate.getStatus(), role, gate.getOpenedAt(),
                gate.getClosedAt(), gate.getResourceVersion()), stateResults.project(state), finalDecision,
                new GateReviewReadResult.Permissions(assignee, assignee, start, discussion,
                        reviewerSlot != null && allowed(() -> { policy.requireReviewExecution(gate, run); return true; }),
                        takeover, reviewerSlot == null ? null : reviewerSlot.getReviewerRole(),
                        reviewerSlot == null ? null : reviewerSlot.getId(),
                        reviewerSlot == null ? null : reviewerSlot.getResourceVersion()),
                new GateReviewReadResult.CommentSummary(history.size(), history.isEmpty() ? null
                        : history.get(history.size() - 1).getCreatedAt()), roleCandidates.resolve(run, participantRoles),
                assigneeRoles, reworkResumeAvailable);
    }

    private boolean allowed(Supplier<Boolean> action) {
        try { return action.get(); }
        catch (ForbiddenException | ConflictException | NotFoundException | ValidationException ex) { return false; }
    }

    @Override public GateReviewStateViewResult startReview(UUID id, StartGateReviewCommand command, User actor) {
        return stateResults.project(reviews.startReview(id, command, actor));
    }
    @Override public GateReviewStateViewResult reviewDecision(UUID id, SubmitGateReviewDecisionCommand command, User actor) {
        return stateResults.project(reviews.reviewDecision(id, command, actor));
    }
    @Override
    public java.util.Optional<OperationGateway.Response<GateReviewVoteReceipt>> acceptOwnedReviewDecision(UUID gateId,
            SubmitGateReviewDecisionCommand command, User actor) {
        return reviews.acceptOwnedReviewDecision(gateId, command, actor);
    }

    @Override public String confirmCommentContext(UUID gateId, CreateGateReviewCommentCommand selection, User actor) {
        if ("api".equalsIgnoreCase(applicationRole.trim())) {
            commentService.requireContextRun(gateId, actor);
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
        return commentService.confirmContext(gateId, selection, actor);
    }

    @Override
    public String confirmCommentContext(UUID gateId, CreateGateReviewCommentCommand selection, User actor,
            String authorization) {
        if (ownerGateContext == null) {
            return confirmCommentContext(gateId, selection, actor);
        }
        return ownerGateContext.confirmComment(commentService.requireContextRun(gateId, actor), gateId, selection, authorization);
    }

    @Override
    public GateReviewCommentResult createConfirmedComment(UUID gateId, CreateGateReviewCommentCommand command, User actor) {
        return commentResults.comment(commentService.createConfirmed(gateId, command, actor,
                selection -> confirmCommentContext(gateId, selection, actor, null)));
    }

    @Override public GateReviewCommentResult createComment(UUID id, CreateGateReviewCommentCommand command, User actor) {
        if (command != null && command.visualContext() != null) return createComment(id, command, actor, null);
        return commentResults.comment(commentService.create(id, command, actor));
    }
    @Override public GateReviewCommentResult createComment(UUID id, CreateGateReviewCommentCommand command, User actor,
            String authorization) {
        return commentResults.comment(commentService.create(id, command, actor,
                () -> confirmCommentContext(id, command, actor, authorization)));
    }
    @Override public GateReviewReplyResult createReply(UUID id, UUID rootId, CreateGateReviewReplyCommand command, User actor) {
        return commentResults.reply(commentService.reply(id, rootId, command, actor));
    }
    @Override public void deleteComment(UUID gateId, UUID messageId, User actor) {
        commentService.delete(gateId, messageId, actor);
    }
    @Override public List<GateReviewCommentResult> listComments(UUID id, User actor) {
        return commentResults.comments(commentService.list(id, actor));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public GateReviewDiscussionResult readDiscussion(UUID gateId, User actor) {
        var messages = commentService.list(gateId, actor);
        return new GateReviewDiscussionResult(discussionSnapshot.version(gateId, messages),
                commentResults.comments(messages), commentService.requiresConfirmedContext(), comments.deletedMessageIds(gateId));
    }

    @Override public boolean requireDecisionAccess(UUID gateId, User actor) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) return false;
        policy.requireMutationAccess(gate.getRunId(), actor);
        return true;
    }

    @Override public void requireAssistantMutationAccess(UUID gateId, User actor) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        policy.requireAssistantMutationAccess(gate, actor);
    }
}
