package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;
import ru.hgd.sdlc.domain.auth.TeamRole;

public record CreateGateReviewCommentCommand(
        Long expectedSlotVersion,
        TeamRole reviewerRole,
        String repositoryAlias,
        String filePath,
        String diffSide,
        String baseSha,
        String headSha,
        SelectionRange range,
        String selectedText,
        String body,
        UUID clientRequestId
) {
    public record SelectionRange(Integer startLine, Integer startColumn, Integer endLine, Integer endColumn) {}
}
