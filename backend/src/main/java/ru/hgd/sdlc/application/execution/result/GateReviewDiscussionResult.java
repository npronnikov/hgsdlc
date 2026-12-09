package ru.hgd.sdlc.application.execution.result;

import java.util.List;

public record GateReviewDiscussionResult(String discussionVersion, List<GateReviewCommentResult> comments) {
    public GateReviewDiscussionResult {
        comments = List.copyOf(comments);
    }
}
