package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Immutable discussion data with current profile attribution projected for this response. */
public record GateReviewCommentResult(
        UUID id, UUID gateId, UUID reviewCycleId, UUID authorUserId,
        String authorUsername, String authorDisplayName, String authorRole,
        String repositoryAlias, String filePath, String diffSide, String baseSha, String headSha,
        Integer startLine, Integer startColumn, Integer endLine, Integer endColumn,
        String selectedText, String body, Instant createdAt, UUID clientRequestId,
        List<GateReviewReplyResult> replies, RunArtifactContext artifactContext,
        @JsonInclude(JsonInclude.Include.NON_NULL) VisualReviewContext visualContext) {}
