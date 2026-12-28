package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.shared.ValidationException;
import java.util.*;

@RestController
@RequestMapping("/api/runtime/gates/{gateId}")
public class GateReviewController {
    private final ExecutionGateReviewUseCase reviews;
    private final GateReviewRestMapper mapper;
    public GateReviewController(ExecutionGateReviewUseCase reviews, GateReviewRestMapper mapper) {
        this.reviews = reviews; this.mapper = mapper;
    }

    @GetMapping("/review") public Map<String,Object> get(@PathVariable UUID gateId, @AuthenticationPrincipal User actor) {
        return mapper.review(reviews.getReview(gateId, actor));
    }
    @PostMapping("/start-review") public Map<String,Object> start(@PathVariable UUID gateId, @RequestBody StartRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) String header, @AuthenticationPrincipal User actor) {
        var key = commandKey(body.clientRequestId(), header);
        var rework = body.rework();
        return mapper.state(reviews.startReview(gateId, new StartGateReviewCommand(body.expectedGateVersion(),
                body.initialVerdict(), body.comment(), rework == null ? null : new ReworkGateCommand(body.expectedGateVersion(),
                        body.comment(), rework.instruction(), rework.keepChanges(), rework.sessionPolicy(),
                        rework.reviewedArtifactVersionIds(), rework.reviewCommentsIncluded(), rework.expectedDiscussionVersion(),
                        rework.manualInstruction(), rework.selectedMessageIds(), rework.selectedReviewSlotIds()), key), actor));
    }
    @PostMapping("/review-decision")
    public ResponseEntity<?> decide(@PathVariable UUID gateId, @RequestBody DecisionRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) String header, @AuthenticationPrincipal User actor) {
        var command = new SubmitGateReviewDecisionCommand(body.expectedCycleVersion(), body.reviewerRole(), body.verdict(),
                body.comment(), commandKey(body.clientRequestId(), header));
        var owned = reviews.acceptOwnedReviewDecision(gateId, command, actor);
        if (owned.isPresent()) {
            var response = owned.get();
            var receipt = response.body();
            return ResponseEntity.status(response.status()).body(receipt.accepted() != null
                    ? receipt.accepted() : mapper.state(receipt.review()));
        }
        return ResponseEntity.ok(mapper.state(reviews.reviewDecision(gateId, command, actor)));
    }
    @GetMapping("/review-comments")
    public Object comments(@PathVariable UUID gateId,
            @RequestHeader(name = "X-Include-Discussion-Version", defaultValue = "false") boolean includeVersion,
            @AuthenticationPrincipal User actor) {
        if (!includeVersion) {
            return reviews.listComments(gateId, actor).stream().map(mapper::comment).toList();
        }
        var discussion = reviews.readDiscussion(gateId, actor);
        return Map.of("discussion_version", discussion.discussionVersion(),
                "confirmed_context_required", discussion.confirmedContextRequired(),
                "deleted_message_ids", discussion.deletedMessageIds(),
                "comments", discussion.comments().stream().map(mapper::comment).toList());
    }
    @PostMapping("/review-comments") public Map<String,Object> comment(@PathVariable UUID gateId, @RequestBody CommentRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) String header,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User actor) {
        var request = commentCommand(body, commandKey(body.clientRequestId(), header));
        return mapper.comment(request.visualContext() == null ? reviews.createComment(gateId, request, actor)
                : reviews.createComment(gateId, request, actor, authorization));
    }

    @PostMapping("/review-comments/context")
    public Map<String, String> confirmContext(@PathVariable UUID gateId, @RequestBody CommentRequest body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User actor) {
        return Map.of("context_signature", reviews.confirmCommentContext(gateId, commentCommand(body, null), actor, authorization));
    }

    private CreateGateReviewCommentCommand commentCommand(CommentRequest body, UUID requestId) {
        var range = body.range();
        return new CreateGateReviewCommentCommand(body.expectedSlotVersion(),
                body.reviewerRole(), body.repositoryAlias(), body.filePath(), body.diffSide(), body.baseSha(), body.headSha(),
                range == null ? null : new CreateGateReviewCommentCommand.SelectionRange(range.startLine(), range.startColumn(), range.endLine(), range.endColumn()),
                body.selectedText(), body.body(), requestId,
                body.artifactContext() == null ? null : new CreateGateReviewCommentCommand.ArtifactContext(
                        body.artifactContext().workspacePath(), body.artifactContext().contentSha256()), body.contextSignature(),
                body.visualContext());
    }

    @PostMapping("/review-comments/{commentId}/replies")
    public Map<String,Object> reply(@PathVariable UUID gateId, @PathVariable UUID commentId, @RequestBody ReplyRequest body,
            @RequestHeader(name = "Idempotency-Key", required = false) String header, @AuthenticationPrincipal User actor) {
        return mapper.reply(reviews.createReply(gateId, commentId,
                new CreateGateReviewReplyCommand(body.body(), commandKey(body.clientRequestId(), header)), actor));
    }

    @DeleteMapping("/review-comments/{messageId}")
    public ResponseEntity<Void> deleteComment(@PathVariable UUID gateId, @PathVariable UUID messageId,
            @AuthenticationPrincipal User actor) {
        reviews.deleteComment(gateId, messageId, actor);
        return ResponseEntity.noContent().build();
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReplyRequest(String body, String clientRequestId) {}

    static UUID requireUuid(String value) {
        try {
            UUID key = UUID.fromString(value);
            if (!key.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return key;
        } catch (IllegalArgumentException | NullPointerException ex) { throw new ValidationException("A canonical UUID request key is required"); }
    }
    private UUID commandKey(String value, String header) {
        UUID key = requireUuid(value);
        if (header != null && !key.equals(requireUuid(header))) throw new ValidationException("Idempotency-Key must match client_request_id");
        return key;
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record StartRequest(Long expectedGateVersion, GateReviewVerdict initialVerdict, String comment, ReworkRequest rework, String clientRequestId) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReworkRequest(String instruction, Boolean keepChanges, String sessionPolicy,
            List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded, String expectedDiscussionVersion,
            String manualInstruction, List<UUID> selectedMessageIds, List<UUID> selectedReviewSlotIds) {
        public ReworkRequest(String instruction, Boolean keepChanges, String sessionPolicy, List<UUID> reviewedArtifactVersionIds) {
            this(instruction, keepChanges, sessionPolicy, reviewedArtifactVersionIds, null, null, null, null, null);
        }
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DecisionRequest(Long expectedCycleVersion, TeamRole reviewerRole, GateReviewVerdict verdict, String comment, String clientRequestId) {
        // Reviewer Rework is only a verdict; never silently accept assignee policies or a claimed actor.
        @JsonAnySetter public void rejectUnknown(String name, Object value) { throw new ValidationException("Unsupported reviewer field: " + name); }
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Range(Integer startLine, Integer startColumn, Integer endLine, Integer endColumn) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CommentRequest(Long expectedSlotVersion, TeamRole reviewerRole, String repositoryAlias, String filePath,
            String diffSide, String baseSha, String headSha, Range range, String selectedText, String body, String clientRequestId,
            ArtifactContextRequest artifactContext, String contextSignature, VisualReviewContext visualContext) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ArtifactContextRequest(String workspacePath, String contentSha256) {}
}
