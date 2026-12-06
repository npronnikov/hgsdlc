package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;

import java.util.List;
import java.util.UUID;

/** Database-only snapshot committed with the last vote and the durable queue entry. */
public record AcceptedReviewOutcome(UUID cycleId, long cycleVersion, GateReviewVerdict verdict,
                                    String initialDecisionJson, AcceptedReworkSnapshot rework,
                                    List<UUID> includedCommentIds, JsonNode discussion,
                                    UUID gateAttemptId, long assignmentVersion) {
    public AcceptedReviewOutcome { includedCommentIds = List.copyOf(includedCommentIds); }
}
