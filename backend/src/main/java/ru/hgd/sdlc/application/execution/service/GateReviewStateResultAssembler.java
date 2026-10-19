package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.support.ReviewDisplayNames;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.application.execution.result.GateReviewStateViewResult;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;

@Component
public class GateReviewStateResultAssembler {
    private final ReviewDisplayNames displayNames;

    public GateReviewStateResultAssembler(ReviewDisplayNames displayNames) { this.displayNames = displayNames; }

    public GateReviewStateResult snapshot(GateInstanceEntity gate, GateReviewCycleEntity cycle,
            List<GateReviewSlotEntity> slots) {
        var cycleResult = cycle == null ? null : new GateReviewStateResult.Cycle(cycle.getId(),
                cycle.getInitialVerdict(), cycle.getInitialDecisionPayloadJson(), cycle.getInitiatedByUserId(),
                cycle.getInitiatedByUsername(), cycle.getStatus(), cycle.getStartedAt(), cycle.getCompletedAt(),
                cycle.getResourceVersion());
        var slotResults = slots.stream().sorted(Comparator.comparing(slot -> slot.getReviewerRole().name()))
                .map(slot -> new GateReviewStateResult.Slot(slot.getId(), slot.getReviewerRole(), slot.getReviewerUserId(),
                        slot.getReviewerUsername(), slot.getStatus(), slot.getDecisionComment(), slot.getClaimedAt(),
                        slot.getDecidedAt(), slot.getResourceVersion())).toList();
        return new GateReviewStateResult(gate.getId(), gate.getRunId(), gate.getStatus(), gate.getResourceVersion(),
                TeamRole.valueOf(gate.getAssigneeRole()), cycleResult, slotResults);
    }

    public GateReviewStateViewResult project(GateReviewStateResult state) {
        var ids = new HashSet<UUID>();
        var cycle = state.cycle();
        if (cycle != null && cycle.initiatedByUserId() != null) ids.add(cycle.initiatedByUserId());
        state.slots().forEach(slot -> { if (slot.reviewerUserId() != null) ids.add(slot.reviewerUserId()); });
        var names = displayNames.resolve(ids);
        var reviewers = new HashMap<UUID, String>();
        state.slots().forEach(slot -> {
            var name = slot.reviewerUserId() == null ? null
                    : names.getOrDefault(slot.reviewerUserId(), slot.reviewerUsername());
            if (name != null) reviewers.put(slot.id(), name);
        });
        return new GateReviewStateViewResult(state, cycle == null ? null
                : names.getOrDefault(cycle.initiatedByUserId(), cycle.initiatedByUsername()), reviewers);
    }
}
