package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.FrozenDiscussion;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartGateReviewCommand;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewFinalizer;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.application.execution.result.GateReviewVoteReceipt;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/** Starts the sole optional review cycle; final decisions keep the existing workflow executor. */
@Service
public class GateReviewService {
    private final HumanApprovalContract approvalContract;
    private final ExecutionGateInstanceRepository gates;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final GateReviewCommentRepository reviewComments;
    private final GateReviewDiscussionSnapshot discussionSnapshot;
    private final GateReworkInstructionService reworkInstructions;
    private OwnedGateAdmission ownedAdmission;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnedAdmission(OwnedGateAdmission ownedAdmission) {
        this.ownedAdmission = ownedAdmission;
    }
    private final GateReviewPolicyService policy;
    private final GateDecisionPolicyService decisions;
    private final GateReviewRequestReceiptService receipts;
    private final RunWorkflowLockService workflowLocks;
    private final ObjectMapper mapper;
    private final Optional<GateReviewFinalizer> finalizer;
    private final GateReviewStateResultAssembler stateResults;

    public GateReviewService(ExecutionGateInstanceRepository gates, GateReviewCycleRepository cycles,
            GateReviewSlotRepository slots, GateReviewCommentRepository reviewComments,
            GateReviewPolicyService policy, GateDecisionPolicyService decisions,
            GateReviewRequestReceiptService receipts, RunWorkflowLockService workflowLocks, ObjectMapper mapper,
            Optional<GateReviewFinalizer> finalizer,
            GateReviewStateResultAssembler stateResults, HumanApprovalContract approvalContract,
            GateReviewDiscussionSnapshot discussionSnapshot, GateReworkInstructionService reworkInstructions) {
        this.approvalContract = approvalContract;
        this.gates = gates;
        this.cycles = cycles;
        this.slots = slots;
        this.reviewComments = reviewComments;
        this.discussionSnapshot = discussionSnapshot;
        this.reworkInstructions = reworkInstructions;
        this.policy = policy;
        this.decisions = decisions;
        this.receipts = receipts;
        this.workflowLocks = workflowLocks;
        this.mapper = mapper;
        this.finalizer = finalizer;
        this.stateResults = stateResults;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewStateResult startReview(UUID gateId, StartGateReviewCommand command, User actor) {
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        policy.requireMutationAccess(gate.getRunId(), actor);
        validateCommand(command, actor);
        // Never enter the owned receipt transaction with DB guards. Workflow -> short DB gate guard.
        return workflowLocks.withLock(gate.getRunId(), () -> {
            // Access may have changed while waiting for the workflow lock, including on exact replay.
            policy.requireMutationAccess(gate.getRunId(), actor);
            return receipts.executeInTransactionWithFlush(gateId, "start_review", actor.getId(),
                    command.clientRequestId(), command, GateReviewStateResult.class,
                    flush -> startGuarded(gateId, command, actor, flush));
        });
    }

    private GateReviewStateResult startGuarded(UUID gateId, StartGateReviewCommand command, User actor, Runnable flush) {
        var gate = ownedAdmission == null
                ? gates.findByIdForUpdate(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId))
                : ownedAdmission.lockGate(gateId).gate();
        var run = policy.requireMutationAccess(gate.getRunId(), actor);
        policy.requireAssigneeAction(gate, run, actor);
        if (gate.getStatus() != GateStatus.AWAITING_ASSIGNEE_DECISION || cycles.findByGateId(gateId).isPresent()) {
            throw new ConflictException("This gate cannot start another review cycle");
        }
        decisions.validateApproveGateState(gate, command.expectedGateVersion());
        policy.requireReviewExecution(gate, run);
        var flow = decisions.parseFlowSnapshot(run);
        var node = decisions.requireNode(flow, gate.getNodeId());
        var assignee = HumanApprovalContract.assignee(node);
        if (!NodeKind.HUMAN_APPROVAL.equals(decisions.normalizeNodeKind(node))
                || !assignee.name().equals(gate.getAssigneeRole())) {
            throw new ValidationException("Approval gate does not match its launch snapshot");
        }
        var reviewers = HumanApprovalContract.reviewers(node);
        if (reviewers.isEmpty()) throw new ConflictException("Reviewers are not configured for this gate");
        if (reviewers.stream().distinct().count() != reviewers.size() || reviewers.contains(assignee.name())) {
            throw new ValidationException("Invalid reviewer roles in launch snapshot");
        }

        Object initial;
        if (command.initialVerdict() == GateReviewVerdict.REWORK) {
            var rework = command.rework();
            // Nested REST data need not repeat expected_gate_version. Persist the existing executor's command.
            var effective = new ReworkGateCommand(command.expectedGateVersion(), command.comment(), rework.instruction(),
                    rework.keepChanges(), rework.sessionPolicy(), rework.reviewedArtifactVersionIds(),
                    rework.reviewCommentsIncluded(), rework.expectedDiscussionVersion(), rework.manualInstruction(),
                    rework.selectedMessageIds(), rework.selectedReviewSlotIds());
            decisions.validateReworkCommand(effective);
            decisions.validateReworkGateState(gate, effective.expectedGateVersion());
            var discussion = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
            boolean freezeDiscussion = ownedAdmission != null && (Boolean.TRUE.equals(effective.reviewCommentsIncluded())
                    || effective.selectedMessageIds() != null);
            if (!freezeDiscussion && effective.expectedDiscussionVersion() != null) {
                discussionSnapshot.requireVersion(gateId, discussion, effective.expectedDiscussionVersion());
            }
            decisions.requireKeepChangesForFileComments(effective, discussion);
            String target = node.getHandlerTransition(TransitionName.ON_REWORK);
            decisions.validateTransition(run, target, TransitionName.ON_REWORK);
            decisions.resolveReworkPlan(run, flow, target, effective);
            if (freezeDiscussion) {
                var frozen = reworkInstructions.freezeApproval(gate, effective,
                        GateDecisionExecution.human(actor.getUsername()), discussion);
                ObjectNode snapshot = mapper.valueToTree(effective);
                snapshot.put("instruction", frozen.instruction());
                snapshot.set(FrozenDiscussion.FIELD, mapper.valueToTree(frozen));
                initial = snapshot;
            } else {
                initial = effective;
            }
        } else {
            initial = new ApproveGateCommand(command.expectedGateVersion(), command.comment(), null);
        }
        String payload;
        try {
            payload = mapper.writeValueAsString(initial);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to serialize initial gate decision");
        }

        var cycle = cycles.save(GateReviewCycleEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                .initialVerdict(command.initialVerdict()).initialDecisionPayloadJson(payload)
                .initiatedByUserId(actor.getId()).initiatedByUsername(actor.getUsername())
                .status(GateReviewCycleStatus.IN_PROGRESS).startedAt(Instant.now()).build());
        var savedSlots = new ArrayList<GateReviewSlotEntity>();
        for (String reviewer : reviewers) {
            savedSlots.add(slots.save(GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycle.getId())
                    .reviewerRole(TeamRole.valueOf(reviewer)).status(GateReviewSlotStatus.PENDING).build()));
        }
        gate.setStatus(GateStatus.REVIEW_IN_PROGRESS);
        gate = gates.save(gate);
        // Version fields change at flush; copy scalars only afterward, in the same receipt transaction.
        flush.run();
        return stateResults.snapshot(gate, cycle, savedSlots);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateReviewStateResult reviewDecision(UUID gateId, SubmitGateReviewDecisionCommand command, User actor) {
        var localFinalizer = finalizer.orElseThrow(
                () -> new RunWorkerUnavailableException("Worker-owned review admission is unavailable"));
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        policy.requireMutationAccess(gate.getRunId(), actor);
        validateVote(command, actor);
        // No workflow lock while holding DB guards: finalization may run only after this transaction commits.
        var result = receipts.executeInTransactionWithFlush(gateId, "decision", actor.getId(), command.clientRequestId(),
                command, GateReviewStateResult.class, flush -> decideGuarded(gateId, command, actor, flush));
        if (result.cycle().status() == GateReviewCycleStatus.COMPLETED_UNANIMOUS) {
            localFinalizer.tryFinalize(result.cycle().id());
        }
        return result;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<OperationGateway.Response<GateReviewVoteReceipt>> acceptOwnedReviewDecision(UUID gateId,
            SubmitGateReviewDecisionCommand command, User actor) {
        if (ownedAdmission == null) return Optional.empty();
        var gate = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        policy.requireMutationAccess(gate.getRunId(), actor);
        validateVote(command, actor);
        var response = ownedAdmission.acceptReviewVote(gateId, command, actor,
                () -> requireCurrentVoteAccess(gate, command, actor), locked -> {
                    var snapshot = decideGuarded(locked.gate(), locked.run(), command, actor, cycles::flush);
                    if (snapshot.cycle().status() == GateReviewCycleStatus.COMPLETED_UNANIMOUS) {
                        var accepted = ownedAdmission.queueReviewOutcome(locked, snapshot.cycle().id(), actor);
                        return new OperationGateway.Response<>(202, new OwnedGateAdmission.ReviewVoteSnapshot(null, accepted));
                    }
                    var review = new OwnedGateAdmission.ReviewVoteSnapshot.ReviewState(snapshot);
                    return new OperationGateway.Response<>(200, new OwnedGateAdmission.ReviewVoteSnapshot(review, null));
                });
        var receipt = response.body();
        var result = receipt.review() == null ? new GateReviewVoteReceipt(null, receipt.accepted())
                : new GateReviewVoteReceipt(stateResults.project(receipt.review().state()), null);
        return Optional.of(new OperationGateway.Response<>(response.status(), result));
    }

    private void requireCurrentVoteAccess(GateInstanceEntity gate, SubmitGateReviewDecisionCommand command, User actor) {
        policy.requireMutationAccess(gate.getRunId(), actor);
        var cycle = cycles.findByGateId(gate.getId());
        // A missing cycle has no reviewer identity to check. The fresh command still checks its mode and phase.
        if (cycle.isPresent()) {
            var slot = slots.findByCycleId(cycle.orElseThrow().getId()).stream()
                    .filter(row -> row.getReviewerRole() == command.reviewerRole()).findFirst()
                    .orElseThrow(() -> new ValidationException("Reviewer role is not configured"));
            policy.requireReviewerAccess(gate.getRunId(), slot.getReviewerRole(), slot.getReviewerUserId(), actor);
        }
    }

    private GateReviewStateResult decideGuarded(UUID gateId, SubmitGateReviewDecisionCommand command,
            User actor, Runnable flush) {
        var gate = gates.findByIdForUpdate(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        return decideGuarded(gate, policy.requireMutationAccess(gate.getRunId(), actor), command, actor, flush);
    }

    private GateReviewStateResult decideGuarded(GateInstanceEntity gate, RunEntity run,
            SubmitGateReviewDecisionCommand command, User actor, Runnable flush) {
        UUID gateId = gate.getId();
        policy.requireHumanWriteAccess(run, actor);
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        HumanApprovalContract.requireApprovalContext(gate, run);
        approvalContract.requireNoFinalizationIntent(gate);
        policy.requireReviewExecution(gate, run);
        if (gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS) throw new ConflictException("Review is not in progress");
        var cycleId = cycles.findByGateId(gateId).orElseThrow(() -> new NotFoundException("Review cycle is missing")).getId();
        var cycle = cycles.findByIdForUpdate(cycleId).orElseThrow(() -> new NotFoundException("Review cycle is missing"));
        if (cycle.getStatus() != GateReviewCycleStatus.IN_PROGRESS
                || cycle.getResourceVersion() != command.expectedCycleVersion()) {
            throw new ConflictException("Review cycle changed or is final");
        }
        var all = slots.findByCycleId(cycleId);
        var candidate = all.stream().filter(s -> s.getReviewerRole() == command.reviewerRole()).findFirst()
                .orElseThrow(() -> new ValidationException("Reviewer role is not configured"));
        var slot = slots.findByIdForUpdate(candidate.getId()).orElseThrow(() -> new ConflictException("Reviewer slot is missing"));
        policy.requireReviewerAction(gate, run, slot, actor);
        if (slot.getStatus() != GateReviewSlotStatus.PENDING && slot.getStatus() != GateReviewSlotStatus.IN_PROGRESS) {
            throw new ConflictException("Reviewer verdict is immutable");
        }
        var now = Instant.now();
        if (slot.getStatus() == GateReviewSlotStatus.PENDING) {
            slot.setReviewerUserId(actor.getId());
            slot.setReviewerUsername(actor.getUsername());
            slot.setClaimedAt(now);
        }
        slot.setStatus(command.verdict() == GateReviewVerdict.APPROVE
                ? GateReviewSlotStatus.APPROVED : GateReviewSlotStatus.REWORK_REQUESTED);
        slot.setDecisionComment(command.comment());
        slot.setDecidedAt(now);
        slots.save(slot);
        // Even an intermediate verdict must invalidate the cycle version; it has no ordinary dirty field.
        cycles.advanceVersion(cycle);
        if (all.stream().allMatch(s -> s.getStatus() == GateReviewSlotStatus.APPROVED
                || s.getStatus() == GateReviewSlotStatus.REWORK_REQUESTED)) {
            var matching = cycle.getInitialVerdict() == GateReviewVerdict.APPROVE
                    ? GateReviewSlotStatus.APPROVED : GateReviewSlotStatus.REWORK_REQUESTED;
            boolean unanimous = all.stream().allMatch(s -> s.getStatus() == matching);
            cycle.setStatus(unanimous ? GateReviewCycleStatus.COMPLETED_UNANIMOUS : GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
            cycle.setCompletedAt(now);
            cycles.save(cycle);
            if (!unanimous) {
                gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
                gates.save(gate);
            }
        }
        flush.run();
        return stateResults.snapshot(gate, cycle, all);
    }

    private void validateVote(SubmitGateReviewDecisionCommand command, User actor) {
        if (command == null || command.clientRequestId() == null || command.expectedCycleVersion() == null
                || command.expectedCycleVersion() < 0 || command.reviewerRole() == null || command.verdict() == null
                || actor.getId() == null || actor.getUsername() == null || actor.getUsername().isBlank()) {
            throw new ValidationException("Cycle version, role, verdict, UUID request and actor identity are required");
        }
    }

    private void validateCommand(StartGateReviewCommand command, User actor) {
        if (command == null || command.clientRequestId() == null || command.expectedGateVersion() == null
                || command.expectedGateVersion() < 0 || command.initialVerdict() == null
                || actor.getId() == null || actor.getUsername() == null || actor.getUsername().isBlank()) {
            throw new ValidationException("Version, initial_verdict, UUID client_request_id and actor identity are required");
        }
        if ((command.initialVerdict() == GateReviewVerdict.REWORK) != (command.rework() != null)) {
            throw new ValidationException("rework parameters are required only for initial REWORK");
        }
    }
}
