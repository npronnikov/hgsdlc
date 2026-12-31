package ru.hgd.sdlc.application.execution.port.in;

import java.util.List;
import java.util.Optional;
import ru.hgd.sdlc.domain.auth.TeamRole;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;

public interface ExecutionGateReviewUseCase extends GateAssistantMutationAccess {
    void requireStartAccess(UUID gateId, User user);
    void requireCommentAccess(UUID gateId, TeamRole requested, User user);
    TeamRole requireReviewerRole(UUID gateId, TeamRole requested, User actor);

    GateReviewReadResult getReview(UUID gateId, User actor);
    GateReviewStateViewResult startReview(UUID gateId, StartGateReviewCommand command, User actor);
    GateReviewStateViewResult reviewDecision(UUID gateId, SubmitGateReviewDecisionCommand command, User actor);
    default Optional<OperationGateway.Response<GateReviewVoteReceipt>> acceptOwnedReviewDecision(UUID gateId,
            SubmitGateReviewDecisionCommand command, User actor) {
        return Optional.empty();
    }
    String confirmCommentContext(UUID gateId, CreateGateReviewCommentCommand selection, User actor);
    String confirmCommentContext(UUID gateId, CreateGateReviewCommentCommand selection, User actor, String authorization);
    GateReviewCommentResult createConfirmedComment(UUID gateId, CreateGateReviewCommentCommand command, User actor);

    GateReviewCommentResult createComment(UUID gateId, CreateGateReviewCommentCommand command, User actor);
    default GateReviewCommentResult createComment(UUID gateId, CreateGateReviewCommentCommand command, User actor, String authorization) {
        return createComment(gateId, command, actor);
    }
    GateReviewReplyResult createReply(UUID gateId, UUID rootId, CreateGateReviewReplyCommand command, User actor);
    void deleteComment(UUID gateId, UUID messageId, User actor);
    List<GateReviewCommentResult> listComments(UUID gateId, User actor);
    GateReviewDiscussionResult readDiscussion(UUID gateId, User actor);
    boolean requireDecisionAccess(UUID gateId, User actor);
}
