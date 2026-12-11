package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.application.execution.support.GateReviewInstructionBuilder.DecisionContext;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.util.List;

/** Attribution and discussion evidence persisted with the accepted rework request. */
public record FrozenDiscussion(String instruction, List<GateReviewCommentEntity> messages,
        List<DecisionContext> reviewerDecisions) {
    public static final String FIELD = "frozenDiscussion";
}
