package ru.hgd.sdlc.worker.application.result;

import ru.hgd.sdlc.worker.domain.GateReview;

/** A recorded review vote and, when review completes, the committed continuation. */
public record GateReviewDecisionResult(GateReview review, RunActionResult accepted) {}
