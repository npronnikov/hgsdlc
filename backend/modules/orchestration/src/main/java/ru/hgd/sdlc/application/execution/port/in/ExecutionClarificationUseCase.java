package ru.hgd.sdlc.application.execution.port.in;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.UUID;

public interface ExecutionClarificationUseCase {
    Clarification read(UUID gateId, User user);

    /** Recheck the actor even if the answer has already closed the question. */
    void requireAnswerAccess(UUID gateId, User user);

    Decision answer(UUID gateId, long expectedVersion, UUID requestId, JsonNode answers, User user);

    record Clarification(GateView gate, JsonNode originalForm, JsonNode filledForm, JsonNode summary,
                         String answeredBy, boolean canAnswer, boolean workspaceCleared, boolean continuationQueued) {}

    record Decision(UUID gateId, UUID decisionId, RunStatus runStatus) {}
}
