package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateApprovalCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateApprovalTransitions.PendingDecision;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPreparation;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService.AcceptedReview;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService.ChangedReviewSnapshot;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitProgress;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateApprovalApplier {
    private final OwnedGateInputRepository pendingGates;
    private final OwnedGateApprovalTransitions transitions;
    private final OwnedGateInputTransitions guards;
    private final GateDecisionPreparation decisions;
    private final GitReviewService gitReview;
    private final GateApproveCommitService approvalCommits;
    private final ReworkCheckpointReader reworkCheckpoints;
    private final ObjectMapper objectMapper;
    private final RunWorkflowLockService workflowLocks;

    @Transactional(propagation = Propagation.NEVER)
    public Optional<Boolean> applyIfPending(RunWork work) {
        return pendingGates.pendingGateId(work.runId()).map(gateId ->
                workflowLocks.withLock(work.runId(), () -> apply(work, gateId)));
    }

    private boolean apply(RunWork work, UUID gateId) {
        try {
            var pending = transitions.read(work, gateId);
            if (pending.isEmpty()) {
                return false;
            }
            var decision = pending.get();
            return TransitionName.ON_APPROVE.equals(decision.route()) ? applyApproval(work, decision)
                    : applyRework(work, decision);
        } catch (BlockedCommand blocked) {
            guards.reportBlocked(work, gateId, blocked);
            return false;
        } catch (ConflictException conflict) {
            if (!guards.isCurrent(work, gateId)) {
                return false;
            }
            throw conflict;
        }
    }

    private boolean applyApproval(RunWork work, PendingDecision approval) {
        var command = decode(approval, OwnedGateApprovalCommand.class);
        var frozenHeads = approval.payload().get(GateApproveCommitService.REVIEW_HEAD_SHAS);
        if (frozenHeads == null) {
            frozenHeads = approval.payload().path("review_base_head_shas");
        }
        if (command.commandId() == null || command.actorId() == null || TextUtil.trimToNull(command.actorUsername()) == null
                || command.approvalIdentity() == null
                || command.reviewBaseHeadShas() == null || command.reviewTreeShas() == null
                || !frozenHeads.equals(objectMapper.valueToTree(command.reviewBaseHeadShas()))
                || !approval.payload().path(GateApproveCommitService.REVIEW_TREE_SHAS).equals(objectMapper.valueToTree(command.reviewTreeShas()))) {
            throw invalid(approval);
        }
        var actor = command.reviewExecution() == null ? actor(command.actorId(), command.actorUsername())
                : command.reviewExecution();
        var original = command.request();
        var effective = new ApproveGateCommand(approval.gate().getResourceVersion(), original.comment(),
                original.reviewedArtifactVersionIds());
        var review = new AcceptedReview(command.reviewBaseHeadShas(), command.reviewTreeShas(),
                () -> guards.isCurrent(work, command.gateId()));
        try {
            var transition = decisions.prepareApproval(approval.run(), approval.gate(), approval.node(), approval.attempt(),
                    effective, actor, command.approvalIdentity(), review);
            return transitions.finishApproval(work, approval, transition, actor);
        } catch (ChangedReviewSnapshot changed) {
            if (guards.isCurrent(work, command.gateId())) {
                var heads = gitReview.captureReviewBaseHeadShas(approval.run());
                var trees = approvalCommits.captureReviewTreeShas(approval.run(), heads);
                transitions.recordApprovalConflict(work, approval, heads, trees);
            }
            return false;
        }
    }

    private boolean applyRework(RunWork work, PendingDecision pending) {
        var command = decode(pending, OwnedGateReworkCommand.class);
        if (command.commandId() == null || command.actorId() == null || TextUtil.trimToNull(command.actorUsername()) == null
                || command.checkpoint() == null || command.effectiveRequest() == null || command.discussion() == null
                || (pending.gate().getGateKind() == GateKind.HUMAN_APPROVAL
                    && TextUtil.trimToNull(command.discussion().instruction()) == null)
                || !Objects.equals(command.discussion().instruction(), command.effectiveRequest().instruction())
                || !command.targetNodeId().equals(command.checkpoint().targetNodeId())) {
            throw invalid(pending);
        }
        var evidence = reworkCheckpoints.freeze(pending.run(), command.targetNodeId());
        if (!evidence.checkpoint().equals(command.checkpoint())
                || !Objects.equals(evidence.runSessionId(), command.runSessionId())
                || !Objects.equals(evidence.targetAgentSessionId(), command.targetAgentSessionId())) {
            throw new BlockedCommand(command.commandId().toString(), "GATE_REWORK_CHECKPOINT_CHANGED");
        }
        if (!transitions.armRework(work, pending, command)) return false;
        var armed = transitions.read(work, command.gateId()).filter(row -> row.entry().equals(pending.entry()));
        if (armed.isEmpty()) return false;
        var ready = armed.get();
        var actor = command.reviewExecution() == null ? actor(command.actorId(), command.actorUsername())
                : command.reviewExecution();
        var stored = command.effectiveRequest();
        var effective = new ReworkGateCommand(ready.gate().getResourceVersion(), stored.comment(), stored.instruction(),
                stored.keepChanges(), stored.sessionPolicy(), stored.reviewedArtifactVersionIds(), true);
        var transition = decisions.prepareRework(ready.run(), ready.gate(), ready.node(), ready.attempt(), effective,
                actor, stored.instruction(), TextUtil.trimToNull(command.request().sessionPolicy()), command.checkpoint(),
                new RevisitProgress(() -> guards.isCurrent(work, command.gateId()),
                        (alias, sha) -> transitions.recordRestoredRepository(work, ready, alias, sha)));
        return transitions.finishRework(work, ready, transition, actor);
    }

    private GateDecisionExecution actor(UUID actorId, String username) {
        var type = BenchGatePolicyService.isSystemIdentity(actorId, username) ? ActorType.SYSTEM : ActorType.HUMAN;
        return new GateDecisionExecution(type, username, null, null, actorId, username);
    }

    private <T> T decode(PendingDecision pending, Class<T> commandType) {
        try {
            return objectMapper.treeToValue(pending.entry(), commandType);
        } catch (JsonProcessingException malformed) {
            throw invalid(pending);
        }
    }

    private BlockedCommand invalid(PendingDecision pending) {
        return new BlockedCommand(pending.entry().path("command_id").asText(null), "INVALID_GATE_COMMAND");
    }
}
