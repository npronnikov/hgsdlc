package ru.hgd.sdlc.application.execution.result;

/** Intermediate and split votes return review state. An accepted outcome returns the original command receipt. */
public record GateReviewVoteReceipt(GateReviewStateViewResult review, AcceptedGateReply accepted) {}
