package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;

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
        UUID clientRequestId,
        ArtifactContext artifactContext,
        @JsonInclude(JsonInclude.Include.NON_NULL) String contextSignature,
        @JsonInclude(JsonInclude.Include.NON_NULL) VisualReviewContext visualContext
) {
    public CreateGateReviewCommentCommand(Long expectedSlotVersion, TeamRole reviewerRole,
            String repositoryAlias, String filePath, String diffSide, String baseSha, String headSha,
            SelectionRange range, String selectedText, String body, UUID clientRequestId) {
        this(expectedSlotVersion, reviewerRole, repositoryAlias, filePath, diffSide, baseSha, headSha,
                range, selectedText, body, clientRequestId, null);
    }

    public CreateGateReviewCommentCommand(Long expectedSlotVersion, TeamRole reviewerRole,
            String repositoryAlias, String filePath, String diffSide, String baseSha, String headSha,
            SelectionRange range, String selectedText, String body, UUID clientRequestId, ArtifactContext artifactContext) {
        this(expectedSlotVersion, reviewerRole, repositoryAlias, filePath, diffSide, baseSha, headSha,
                range, selectedText, body, clientRequestId, artifactContext, null);
    }

    public CreateGateReviewCommentCommand(Long expectedSlotVersion, TeamRole reviewerRole,
            String repositoryAlias, String filePath, String diffSide, String baseSha, String headSha,
            SelectionRange range, String selectedText, String body, UUID clientRequestId,
            ArtifactContext artifactContext, String contextSignature) {
        this(expectedSlotVersion, reviewerRole, repositoryAlias, filePath, diffSide, baseSha, headSha,
                range, selectedText, body, clientRequestId, artifactContext, contextSignature, null);
    }

    public record ArtifactContext(String workspacePath, String contentSha256) {}

    /** Keep the exact old record shape and order for receipts accepted before this extension. */
    public Object receiptPayload() {
        return artifactContext == null && contextSignature == null && visualContext == null ? new LegacyCommand(expectedSlotVersion, reviewerRole, repositoryAlias,
                filePath, diffSide, baseSha, headSha, range, selectedText, body, clientRequestId) : this;
    }

    private record LegacyCommand(Long expectedSlotVersion, TeamRole reviewerRole, String repositoryAlias,
            String filePath, String diffSide, String baseSha, String headSha, SelectionRange range,
            String selectedText, String body, UUID clientRequestId) {}

    public record SelectionRange(Integer startLine, Integer startColumn, Integer endLine, Integer endColumn) {}
}
