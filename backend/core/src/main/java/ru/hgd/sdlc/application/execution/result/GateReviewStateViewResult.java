package ru.hgd.sdlc.application.execution.result;

import java.util.Map;
import java.util.UUID;

/** Current participant labels, projected after authorization without changing command receipts. */
public record GateReviewStateViewResult(GateReviewStateResult state, String initiatedByDisplayName,
        Map<UUID, String> reviewerDisplayNames) {
    public GateReviewStateViewResult { reviewerDisplayNames = Map.copyOf(reviewerDisplayNames); }
}
