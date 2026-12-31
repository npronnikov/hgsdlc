package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateReviewCommentResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.shared.ValidationException;

@RestController
@RequestMapping("/api/external/v1/gates/{gateId}")
public class ExternalGateCommandController {
    private final ExternalApiAccess access;
    private final ExternalGateCommands commands;

    public ExternalGateCommandController(ExternalApiAccess access, ExternalGateCommands commands) {
        this.access = access;
        this.commands = commands;
    }

    @PostMapping("/submit-input")
    @Idempotent(scope = "gates.external.submit_input")
    public ResponseEntity<Accepted> submitInput(@PathVariable UUID gateId, @RequestBody SubmitInputRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var actor = access.actor(principal);
        var receipt = IdempotencyAspect.delegatedRequest(AcceptedGateReply.class);
        return accepted(commands.submitInput(actor, gateId, request, receipt));
    }

    @PostMapping("/approve")
    @Idempotent(scope = "gates.external.approve")
    public ResponseEntity<Accepted> approve(@PathVariable UUID gateId, @RequestBody ApproveRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var actor = access.actor(principal);
        var receipt = IdempotencyAspect.delegatedRequest(AcceptedGateReply.class);
        return accepted(commands.approve(actor, gateId, request, receipt));
    }

    @PostMapping("/request-rework")
    @Idempotent(scope = "gates.external.request_rework")
    public ResponseEntity<Accepted> requestRework(@PathVariable UUID gateId, @RequestBody ReworkRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var actor = access.actor(principal);
        var receipt = IdempotencyAspect.delegatedRequest(AcceptedGateReply.class);
        return accepted(commands.requestRework(actor, gateId, request, receipt));
    }

    @PostMapping("/answer-clarification")
    @Idempotent(scope = "gates.external.answer_clarification")
    public ResponseEntity<Decision> answerClarification(@PathVariable UUID gateId, @RequestBody AnswerRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var actor = access.actor(principal);
        var receipt = IdempotencyAspect.delegatedRequest(Decision.class);
        var result = commands.answerClarification(actor, gateId, request, receipt);
        return ResponseEntity.status(result.status()).body(result.body());
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AnswerRequest(JsonNode expectedGateVersion, JsonNode answers) implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Decision(UUID gateId, UUID decisionId, String runStatus) {}

    @PostMapping("/start-review")
    @Idempotent(scope = "gates.external.start_review")
    public ResponseEntity<ReviewStatus> startReview(@PathVariable UUID gateId, @RequestBody StartRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var result = commands.startReview(access.actor(principal), gateId, request,
                IdempotencyAspect.delegatedRequest(ReviewStatus.class));
        return ResponseEntity.status(result.status()).body(result.body());
    }

    @PostMapping("/review-decision")
    @Idempotent(scope = "gates.external.submit_review_decision")
    public ResponseEntity<?> vote(@PathVariable UUID gateId, @RequestBody DecisionRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var result = commands.vote(access.actor(principal), gateId, request,
                IdempotencyAspect.delegatedRequest(VoteReply.class));
        var vote = result.body();
        return ResponseEntity.status(result.status()).body(vote.accepted() != null ? vote.accepted() : vote.review());
    }

    @GetMapping("/review-comments")
    public Discussion list(@PathVariable UUID gateId, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit, @AuthenticationPrincipal ApiKeyPrincipal principal) {
        return commands.discussion(access.actor(principal), gateId, cursor, limit);
    }

    @PostMapping("/review-comments")
    @Idempotent(scope = "gates.external.add_review_comment")
    public ResponseEntity<ThreadView> comment(@PathVariable UUID gateId, @RequestBody CommentRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal) {
        var result = commands.comment(access.actor(principal), gateId, request,
                IdempotencyAspect.delegatedRequest(ThreadView.class));
        return ResponseEntity.status(result.status()).body(result.body());
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record StartRequest(Long expectedGateVersion, GateReviewVerdict initialVerdict, String comment,
                               ReviewRework rework) implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReviewRework(String instruction, Boolean keepChanges, String sessionPolicy,
            List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded, String expectedDiscussionVersion,
            String manualInstruction, List<UUID> selectedMessageIds, List<UUID> selectedReviewSlotIds)
            implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DecisionRequest(Long expectedCycleVersion, TeamRole reviewerRole, GateReviewVerdict verdict,
                                  String comment) implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReviewStatus(UUID gateId, UUID runId, String phase, long gateVersion, long cycleVersion) {}

    public record VoteReply(ReviewStatus review, Accepted accepted) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Range(Integer startLine, Integer startColumn, Integer endLine, Integer endColumn)
            implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ArtifactContext(String workspacePath, String contentSha256) implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CommentRequest(Long expectedSlotVersion, TeamRole reviewerRole, String repositoryAlias,
            String filePath, String diffSide, String baseSha, String headSha, Range range, String selectedText,
            String body, ArtifactContext artifactContext) implements StrictRequest {
        CreateGateReviewCommentCommand command(UUID requestId) {
            var selection = range == null ? null : new CreateGateReviewCommentCommand.SelectionRange(
                    range.startLine(), range.startColumn(), range.endLine(), range.endColumn());
            var artifact = artifactContext == null ? null : new CreateGateReviewCommentCommand.ArtifactContext(
                    artifactContext.workspacePath(), artifactContext.contentSha256());
            return new CreateGateReviewCommentCommand(expectedSlotVersion, reviewerRole, repositoryAlias, filePath,
                    diffSide, baseSha, headSha, selection, selectedText, body, requestId, artifact);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Discussion(String discussionVersion, List<ThreadView> threads,
                             @JsonInclude(JsonInclude.Include.ALWAYS) String nextCursor) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Reply(UUID id, String authorRole, String authorDisplayName, String body, Instant createdAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Visual(String type, UUID artifactVersionId, String fileSha256, String elementId) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ThreadView(UUID id, UUID reviewCycleId, String authorRole, String authorDisplayName,
            String repositoryAlias, String filePath, String diffSide, String baseSha, String headSha, Range range,
            String selectedText, String body, Instant createdAt, List<Reply> replies, ArtifactContext artifactContext,
            Visual visualContext) {
        static ThreadView of(GateReviewCommentResult root) {
            var range = root.startLine() == null ? null : new Range(
                    root.startLine(), root.startColumn(), root.endLine(), root.endColumn());
            var replies = root.replies().stream().map(reply -> new Reply(reply.id(), reply.authorRole(),
                    reply.authorDisplayName(), reply.body(), reply.createdAt())).toList();
            var file = root.artifactContext();
            var artifact = file == null ? null : new ArtifactContext(file.workspacePath(), file.contentSha256());
            var context = root.visualContext();
            var visual = context == null ? null : new Visual("VISUAL", context.artifactVersionId(),
                    context.fileSha256(), context.elementId());
            return new ThreadView(root.id(), root.reviewCycleId(), root.authorRole(), root.authorDisplayName(),
                    root.repositoryAlias(), root.filePath(), root.diffSide(), root.baseSha(), root.headSha(), range,
                    root.selectedText(), root.body(), root.createdAt(), replies, artifact, visual);
        }
    }

    private ResponseEntity<Accepted> accepted(OperationGateway.Response<AcceptedGateReply> result) {
        return ResponseEntity.status(result.status())
                .body(new Accepted(result.body().gateId(), result.body().runId(), true));
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Accepted(UUID gateId, UUID runId, boolean accepted) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ApproveRequest(Long expectedGateVersion, String comment, List<UUID> reviewedArtifactVersionIds) implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReworkRequest(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
            String sessionPolicy, List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded,
            String expectedDiscussionVersion, String manualInstruction, List<UUID> selectedMessageIds,
            List<UUID> selectedReviewSlotIds) implements StrictRequest {}

    interface StrictRequest {
        @JsonAnySetter
        default void reject(String ignored, Object value) {
            throw new ValidationException("Unexpected gate command field");
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SubmitInputRequest(Long expectedGateVersion, List<ArtifactRequest> artifacts, String comment)
            implements StrictRequest {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ArtifactRequest(String artifactKey, String path, String scope, String contentBase64)
            implements StrictRequest {}
}
