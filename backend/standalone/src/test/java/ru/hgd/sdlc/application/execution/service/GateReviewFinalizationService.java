package ru.hgd.sdlc.application.execution.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewFinalizer;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import java.util.List;
import java.util.UUID;

/** Restarts frozen outcomes, never reviewer votes. External effects are serialized only within this JVM. */
@Service
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@RequiredArgsConstructor
public class GateReviewFinalizationService implements GateReviewFinalizer {
    private static final Logger log = LoggerFactory.getLogger(GateReviewFinalizationService.class);
    private final GateReviewCycleRepository cycles;
    private final ExecutionGateInstanceRepository gates;
    private final GateDecisionService decisions;
    private final RunWorkflowLockService workflowLocks;
    private final JsonPayloads json;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult finalizeIfReady(UUID cycleId) {
        var cycle = cycles.findById(cycleId).orElseThrow(() -> new NotFoundException("Review cycle not found"));
        var gate = gates.findById(cycle.getGateId()).orElseThrow(() -> new NotFoundException("Gate not found"));
        return workflowLocks.withLock(gate.getRunId(), () -> {
            var current = gates.findById(gate.getId()).orElseThrow();
            if (cycle.getStatus() != GateReviewCycleStatus.COMPLETED_UNANIMOUS
                    || current.getStatus() != GateStatus.REVIEW_IN_PROGRESS || hasAcceptedWorkerCommand(current)) return null;
            return decisions.applyReviewOutcome(gate.getId(), cycleId);
        });
    }

    @Override
    public void tryFinalize(UUID cycleId) {
        try { finalizeIfReady(cycleId); }
        catch (RuntimeException ex) { log.warn("gate_review_finalization_pending cycle_id={} reason={}", cycleId, ex.getMessage()); }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recoverPendingOutcomes() {
        for (var cycle : cycles.findUnanimousOutcomes()) tryFinalize(cycle.getId());
        for (var gate : gates.findByStatusInOrderByOpenedAtAsc(List.of(GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, GateStatus.REVIEW_IN_PROGRESS))) {
            try {
                var payload = json.parseMap(gate.getPayloadJson());
                if (!(payload.get(GateFinalizationIntent.PAYLOAD_KEY) instanceof java.util.Map<?, ?> intent)
                        || "worker_rework".equals(intent.get("kind"))) continue;
                workflowLocks.withLock(gate.getRunId(), () -> {
                    var current = gates.findById(gate.getId()).orElseThrow();
                    if (current.getClosedAt() != null || current.getStatus() == GateStatus.CANCELLED) return;
                    decisions.recoverFinalization(gate.getId());
                });
            } catch (RuntimeException ex) {
                log.warn("gate_finalization_recovery_pending gate_id={} reason={}", gate.getId(), ex.getMessage());
            }
        }
    }

    private boolean hasAcceptedWorkerCommand(GateInstanceEntity gate) {
        Object commands = json.parseMap(gate.getPayloadJson()).get("worker_commands");
        return commands instanceof List<?> entries && entries.stream().anyMatch(entry ->
                entry instanceof java.util.Map<?, ?> command && "ACCEPTED".equals(command.get("status")));
    }

    public record Finalized(UUID runId, long debugContinuationEpoch) {}
}
