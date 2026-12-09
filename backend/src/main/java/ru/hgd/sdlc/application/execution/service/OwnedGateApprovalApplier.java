package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.BlockedCommand;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateApprovalApplier {
    private final OwnedGateInputRepository pendingGates;
    private final OwnedGateApprovalTransitions transitions;
    private final OwnedGateInputTransitions guards;
    private final GateDecisionService decisions;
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
            var approval = pending.get();
            var command = approval.command();
            var actor = new GateDecisionExecution(ActorType.HUMAN, command.actorUsername(), null, null,
                    command.actorId(), command.actorUsername());
            var original = command.request();
            var effective = new ApproveGateCommand(approval.gate().getResourceVersion(), original.comment(),
                    original.reviewedArtifactVersionIds());
            var transition = decisions.prepareApproval(approval.run(), approval.gate(), approval.node(), approval.attempt(),
                    effective, actor, command.approvalIdentity(), () -> guards.isCurrent(work, gateId));
            return transitions.finishApplied(work, command, transition, actor);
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
}
