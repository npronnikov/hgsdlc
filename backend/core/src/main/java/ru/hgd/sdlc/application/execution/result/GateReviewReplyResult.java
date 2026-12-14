package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;

public record GateReviewReplyResult(
        UUID id, UUID gateId, UUID rootCommentId, UUID authorUserId,
        String authorUsername, String authorDisplayName, String authorRole,
        String body, Instant createdAt, UUID clientRequestId) {}
