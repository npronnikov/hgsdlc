package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.UUID;

public record GateReviewDiscussionResult(String discussionVersion, List<GateReviewCommentResult> comments,
                                         boolean confirmedContextRequired, List<UUID> deletedMessageIds) {
    public GateReviewDiscussionResult {
        comments = List.copyOf(comments);
        deletedMessageIds = List.copyOf(deletedMessageIds);
    }
}
