package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.FrozenDiscussion;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder;
import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder.DecisionContext;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Builds the text once while the caller holds the gate finalization guard. */
@Service
public class GateReworkInstructionService {
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;
    private final JsonPayloads json;
    private final GateReviewInstructionBuilder builder;
    private final GateReviewDiscussionSnapshot discussionSnapshot;

    public GateReworkInstructionService(GateReviewCycleRepository cycles, GateReviewSlotRepository slots,
            JsonPayloads json, GateReviewInstructionBuilder builder, GateReviewDiscussionSnapshot discussionSnapshot) {
        this.cycles = cycles;
        this.slots = slots;
        this.json = json;
        this.builder = builder;
        this.discussionSnapshot = discussionSnapshot;
    }

    public String build(GateInstanceEntity gate, ReworkGateCommand command, GateDecisionExecution actor,
            List<GateReviewCommentEntity> comments) {
        // The caller already composed the selected code branches and manual instruction.
        // Reintroducing persisted comments or decision evidence would undo those exclusions.
        if (Boolean.TRUE.equals(command.reviewCommentsIncluded())) {
            return command.instruction();
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            return builder.build(command.instruction(), comments);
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

    public FrozenDiscussion freezeApproval(GateInstanceEntity gate, ReworkGateCommand command,
            GateDecisionExecution actor, List<GateReviewCommentEntity> comments) {
        if (command.selectedMessageIds() != null) {
            return freezeSelected(gate, command, comments);
        }
        if (actor.cycleId() == null && command.expectedDiscussionVersion() != null) {
            discussionSnapshot.requireVersion(gate.getId(), comments, command.expectedDiscussionVersion());
        }
        return freeze(build(gate, command, actor, comments), comments, List.of());
    }

    public FrozenDiscussion freezeSelected(GateInstanceEntity gate, ReworkGateCommand command,
            List<GateReviewCommentEntity> comments) {
        var selected = discussionSnapshot.select(gate.getId(), comments, command.expectedDiscussionVersion(),
                command.selectedMessageIds());
        var reviewerDecisions = selectedReviewerDecisions(gate, command);
        String instruction = Boolean.TRUE.equals(command.reviewCommentsIncluded())
                ? command.instruction()
                : builder.build(command.manualInstruction(), selected, reviewerDecisions);
        return freeze(instruction, selected, reviewerDecisions);
    }

    private FrozenDiscussion freeze(String instruction, List<GateReviewCommentEntity> messages,
            List<DecisionContext> reviewerDecisions) {
        if (TextUtil.trimToNull(instruction) == null) {
            throw new ValidationException("Rework requires an instruction or confirmed review messages");
        }
        return new FrozenDiscussion(instruction, messages, reviewerDecisions);
    }

    private List<DecisionContext> selectedReviewerDecisions(GateInstanceEntity gate, ReworkGateCommand command) {
        var ids = command.selectedReviewSlotIds();
        if (ids == null || ids.isEmpty()) return List.of();
        var remaining = new LinkedHashSet<>(ids);
        if (remaining.contains(null) || remaining.size() != ids.size()) {
            throw new ValidationException("selected_review_slot_ids must contain distinct identifiers");
        }
        var cycle = cycles.findByGateId(gate.getId())
                .orElseThrow(() -> new ConflictException("No review cycle belongs to this Gate"));
        var decisions = slots.findByCycleId(cycle.getId()).stream()
                .filter(slot -> cycle.getId().equals(slot.getReviewCycleId())
                        && slot.getStatus() == GateReviewSlotStatus.REWORK_REQUESTED
                        && TextUtil.trimToNull(slot.getDecisionComment()) != null && remaining.remove(slot.getId()))
                .sorted(Comparator.comparing(GateReviewSlotEntity::getDecidedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(slot -> slot.getId().toString()))
                .map(slot -> new DecisionContext("Reviewer decision", slot.getReviewerUsername(), slot.getReviewerRole().name(),
                        "REWORK", null, slot.getDecisionComment()))
                .toList();
        if (!remaining.isEmpty()) {
            throw new ConflictException("The selected reviewer decision is absent from the Gate review");
        }
        return decisions;
    }

    private String text(Map<String, Object> payload, String key) {
        return payload.get(key) instanceof String value ? value : null;
    }
}
