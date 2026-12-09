package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import java.util.*;

/** Short DB guard, called only after acquiring the run workflow lock. No external I/O. */
@Service
@RequiredArgsConstructor
public class GateReviewOutcomeTxService {
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionRunRepository runs;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final JsonPayloads json;
    private final HumanApprovalContract approvalContract;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome prepare(UUID gateId, UUID cycleId) {
        return prepareGuarded(gateId, cycleId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome prepareInTransaction(UUID gateId, UUID cycleId) {
        return prepareGuarded(gateId, cycleId);
    }

    private Outcome prepareGuarded(UUID gateId, UUID cycleId) {
        GateInstanceEntity gate = gates.findByIdForUpdate(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        RunEntity run = runs.findById(gate.getRunId()).orElseThrow(() -> new NotFoundException("Run not found"));
        return outcome(gate, run, requireMatchingCycle(gate, run, cycleId));
    }

    /** The caller observes an owned command, or holds the Run and Gate guards while applying it. */
    public Outcome readQueuedOutcome(GateInstanceEntity gate, RunEntity run, UUID cycleId) {
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        if (run.getStatus() != RunStatus.QUEUED || gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS
                || gate.getGateKind() != GateKind.HUMAN_APPROVAL || !run.getId().equals(gate.getRunId())
                || !Objects.equals(run.getCurrentNodeId(), gate.getNodeId()) || run.getClearedAt() != null) {
            throw new ConflictException("The Run has no queued review outcome for this Gate");
        }
        var cycle = cycles.findById(cycleId).orElseThrow(() -> new ConflictException("Review cycle not found"));
        return outcome(gate, run, validateUnanimousCycle(gate, cycle));
    }

    private Outcome outcome(GateInstanceEntity gate, RunEntity run, GateReviewCycleEntity cycle) {
        return new Outcome(gate.getResourceVersion(), run.getResourceVersion(), cycle.getInitialVerdict(),
                cycle.getInitialDecisionPayloadJson(), new GateDecisionExecution(ActorType.SYSTEM,
                "gate-review-system", cycle.getId(), cycle.getResourceVersion(),
                cycle.getInitiatedByUserId(), cycle.getInitiatedByUsername()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void validateExecution(GateInstanceEntity gate, RunEntity run, GateDecisionExecution execution, GateReviewVerdict verdict) {
        if (execution == null || execution.actorId() == null || execution.actorType() == null) {
            throw new ConflictException("Explicit decision actor is required");
        }
        Object rawIntent = json.parseMap(gate.getPayloadJson()).get(GateFinalizationIntent.PAYLOAD_KEY);
        if (rawIntent != null) {
            var intent = json.parse(json.toJson(rawIntent), GateFinalizationIntent.class);
            if (!Objects.equals(intent.execution(), execution) || execution.receipt() == null
                    || !Objects.equals(intent.gateId(), gate.getId()) || intent.verdict() != verdict
                    || intent.originPhase() != gate.getStatus()) {
                throw new ConflictException("Final transition does not match the reserved intent");
            }
        } else if (execution.receipt() != null) {
            throw new ConflictException("Finalization intent is missing");
        }
        if (execution.cycleId() != null) {
            GateReviewCycleEntity cycle = requireMatchingCycle(gate, run, execution.cycleId());
            if (cycle.getInitialVerdict() != verdict
                    || execution.actorType() != ActorType.SYSTEM || !"gate-review-system".equals(execution.actorId())
                    || !Objects.equals(execution.cycleVersion(), cycle.getResourceVersion())
                    || !Objects.equals(execution.initiatedByUserId(), cycle.getInitiatedByUserId())
                    || !Objects.equals(execution.initiatedByUsername(), cycle.getInitiatedByUsername())) {
                throw new ConflictException("Review outcome changed before final transition");
            }
        } else if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            approvalContract.requireRun(run);
            approvalContract.requireGate(gate);
            GateReviewPolicyService.requireApprovalContext(gate, run);
            if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
                throw new ConflictException("Direct decisions are unavailable during review");
            }
            if (execution.actorType() == ActorType.SYSTEM
                    && (run.getLaunchSource() != RunLaunchSource.BENCHMARK
                        || !"benchmark-system".equals(execution.actorId()))) {
                throw new ConflictException("Unknown SYSTEM decision source");
            }
        }
    }

    private GateReviewCycleEntity requireMatchingCycle(GateInstanceEntity gate, RunEntity run, UUID cycleId) {
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        GateReviewPolicyService.requireApprovalContext(gate, run);
        if (run.getStatus() != RunStatus.WAITING_GATE || gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS) {
            throw new ConflictException("Gate is not awaiting review finalization");
        }
        GateReviewCycleEntity cycle = cycles.findByIdForUpdate(cycleId)
                .orElseThrow(() -> new ConflictException("Review cycle not found"));
        return validateUnanimousCycle(gate, cycle);
    }

    private GateReviewCycleEntity validateUnanimousCycle(GateInstanceEntity gate, GateReviewCycleEntity cycle) {
        if (!Objects.equals(cycle.getGateId(), gate.getId())
                || cycle.getStatus() != GateReviewCycleStatus.COMPLETED_UNANIMOUS
                || cycle.getCompletedAt() == null || cycle.getInitialVerdict() == null
                || cycle.getInitiatedByUserId() == null || cycle.getInitiatedByUsername() == null) {
            throw new ConflictException("Review cycle is not a complete matching outcome for this gate");
        }
        UUID cycleId = cycle.getId();
        Object configured = json.parseMap(gate.getPayloadJson()).get("reviewers");
        List<GateReviewSlotEntity> persisted = slots.findByCycleId(cycleId);
        if (!(configured instanceof List<?> roles) || roles.isEmpty() || persisted.size() != roles.size()
                || new HashSet<>(roles).size() != roles.size()) {
            throw new ConflictException("Review slots do not match the gate snapshot");
        }
        Set<String> actual = new HashSet<>();
        GateReviewSlotStatus expected = cycle.getInitialVerdict() == GateReviewVerdict.APPROVE
                ? GateReviewSlotStatus.APPROVED : GateReviewSlotStatus.REWORK_REQUESTED;
        for (GateReviewSlotEntity slot : persisted) {
            if (!cycleId.equals(slot.getReviewCycleId()) || slot.getReviewerRole() == null
                    || !actual.add(slot.getReviewerRole().name()) || slot.getStatus() != expected
                    || slot.getReviewerUserId() == null || slot.getDecidedAt() == null) {
                throw new ConflictException("Every reviewer must complete the matching verdict");
            }
        }
        if (!actual.equals(new HashSet<>((List<?>) configured))) {
            throw new ConflictException("Review roles differ from the gate snapshot");
        }
        return cycle;
    }

    public record Outcome(long gateVersion, long runVersion, GateReviewVerdict verdict,
            String initialDecisionPayloadJson, GateDecisionExecution execution) {}
}
