package ru.hgd.sdlc.application.execution.port.in;

import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.domain.auth.User;

public interface ExecutionGateReviewUseCase {
    GateReviewReadResult getReview(UUID gateId, User actor);
    GateReviewStateViewResult startReview(UUID gateId, StartGateReviewCommand command, User actor);
    GateReviewStateViewResult reviewDecision(UUID gateId, SubmitGateReviewDecisionCommand command, User actor);
    GateReviewCommentResult createComment(UUID gateId, CreateGateReviewCommentCommand command, User actor);
    GateReviewReplyResult createReply(UUID gateId, UUID rootId, CreateGateReviewReplyCommand command, User actor);
    List<GateReviewCommentResult> listComments(UUID gateId, User actor);
    GateReviewDiscussionResult readDiscussion(UUID gateId, User actor);
    boolean requireDecisionAccess(UUID gateId, User actor);
    void requireAssistantMutationAccess(UUID gateId, User actor);
}
