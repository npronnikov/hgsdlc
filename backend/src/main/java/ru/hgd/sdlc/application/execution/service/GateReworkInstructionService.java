package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder.DecisionContext;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Builds the text once while the caller holds the gate finalization guard. */
@Service
public class GateReworkInstructionService {
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final JsonPayloads json;
    private final GateReviewInstructionBuilder builder;

    public GateReworkInstructionService(GateReviewCycleRepository cycles, GateReviewSlotRepository slots,
            JsonPayloads json, GateReviewInstructionBuilder builder) {
        this.cycles = cycles;
        this.slots = slots;
        this.json = json;
        this.builder = builder;
    }

    public String build(GateInstanceEntity gate, ReworkGateCommand command, GateDecisionExecution actor,
            List<GateReviewCommentEntity> comments) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            return builder.build(command.instruction(), comments);
        }
        // The caller already composed the selected code branches and manual instruction.
        // Reintroducing persisted comments or decision evidence would undo those exclusions.
        if (Boolean.TRUE.equals(command.reviewCommentsIncluded())) {
            return command.instruction();
        }
        var decisions = new ArrayList<DecisionContext>();
        var cycle = cycles.findByGateId(gate.getId()).orElse(null);
        boolean automatic = actor.cycleId() != null;
        if (cycle != null) {
            Map<String, Object> initial = json.parseMap(cycle.getInitialDecisionPayloadJson());
            decisions.add(new DecisionContext("Initial assignee decision", cycle.getInitiatedByUsername(),
                    gate.getAssigneeRole(), cycle.getInitialVerdict().name(),
                    automatic ? null : text(initial, "instruction"), text(initial, "comment")));
            slots.findByCycleId(cycle.getId()).stream()
                    .filter(slot -> slot.getStatus() == GateReviewSlotStatus.APPROVED
                            || slot.getStatus() == GateReviewSlotStatus.REWORK_REQUESTED)
                    .sorted(Comparator.comparing(GateReviewSlotEntity::getDecidedAt,
                                    Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(slot -> slot.getId().toString()))
                    .forEach(slot -> decisions.add(new DecisionContext("Reviewer decision", slot.getReviewerUsername(),
                            slot.getReviewerRole().name(), slot.getStatus() == GateReviewSlotStatus.APPROVED ? "APPROVE" : "REWORK",
                            null, slot.getDecisionComment())));
        }
        // Automatic finalization reuses the initial command: include its comment only once above.
        if (!automatic && (cycle != null || TextUtil.trimToNull(command.comment()) != null)) {
            decisions.add(new DecisionContext(cycle == null ? "Direct assignee decision" : "Final assignee decision",
                    actor.actorId(), gate.getAssigneeRole(), "REWORK", null, command.comment()));
        }
        return builder.build(command.instruction(), comments, decisions);
    }

    private String text(Map<String, Object> payload, String key) {
        return payload.get(key) instanceof String value ? value : null;
    }
}
