package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.execution.ActorType;
import java.util.Map;
import java.util.UUID;

/** Attribution carried through the same approve/revisit executor, never an authorization principal. */
public record GateDecisionExecution(ActorType actorType, String actorId, UUID cycleId, Long cycleVersion,
        UUID initiatedByUserId, String initiatedByUsername, GateReviewRequestReceiptService.Receipt receipt) {
    public GateDecisionExecution(ActorType actorType, String actorId, UUID cycleId, Long cycleVersion,
            UUID initiatedByUserId, String initiatedByUsername) {
        this(actorType, actorId, cycleId, cycleVersion, initiatedByUserId, initiatedByUsername, null);
    }

    public GateDecisionExecution withReceipt(GateReviewRequestReceiptService.Receipt receipt) {
        return new GateDecisionExecution(actorType, actorId, cycleId, cycleVersion,
                initiatedByUserId, initiatedByUsername, receipt);
    }

    public static GateDecisionExecution human(String actorId) {
        return new GateDecisionExecution(ActorType.HUMAN, actorId, null, null, null, null);
    }

    public void appendAudit(Map<String, Object> payload) {
        payload.put("decision_actor_type", actorType.name());
        payload.put("decision_actor_id", actorId);
        if (cycleId != null) {
            payload.put("review_cycle_id", cycleId);
            payload.put("initial_actor_user_id", initiatedByUserId);
            payload.put("initial_actor_username", initiatedByUsername);
        }
    }
}
