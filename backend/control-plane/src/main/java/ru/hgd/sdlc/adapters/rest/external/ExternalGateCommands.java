package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.Accepted;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.CommentRequest;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.DecisionRequest;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.Discussion;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.ReviewStatus;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.StartRequest;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.ThreadView;
import ru.hgd.sdlc.adapters.rest.external.ExternalGateCommandController.VoteReply;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartGateReviewCommand;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateReviewCommentResult;
import ru.hgd.sdlc.application.execution.result.GateReviewStateViewResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static java.nio.charset.StandardCharsets.UTF_8;

public class ExternalGateCommands {
    private final ExternalGateQueryService gates;
    private final GateCommandUseCase admission;
    private final ExecutionClarificationUseCase clarifications;
    private final OperationGateway gateway;
    private final ExecutionGateReviewUseCase reviews;
    private final ObjectMapper mapper;

    public ExternalGateCommands(ExternalGateQueryService gates, GateCommandUseCase admission,
                                ExecutionClarificationUseCase clarifications, OperationGateway gateway,
                                ExecutionGateReviewUseCase reviews, ObjectMapper mapper) {
        this.mapper = mapper;
        this.reviews = reviews;
        this.clarifications = clarifications;
        this.gateway = gateway;
        this.gates = gates;
        this.admission = admission;
    }

    public OperationGateway.Response<AcceptedGateReply> approve(ExternalActor actor, UUID gateId,
            ExternalGateCommandController.ApproveRequest request, OperationGateway.Request<AcceptedGateReply> receipt) {
        var user = actor.requireUser();
        gates.requireGateView(actor, gateId);
        if (admission.requireDecisionAccess(gateId, user) != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Expected a human_approval gate");
        }
        var reviewed = request.reviewedArtifactVersionIds();
        if (reviewed == null) throw new ValidationException("reviewed_artifact_version_ids is required");
        validateReviewed(reviewed);
        var command = new ApproveGateCommand(request.expectedGateVersion(), request.comment(), reviewed);
        return admission.acceptExternalApproval(gateId, command, receipt, user);
    }

    public OperationGateway.Response<AcceptedGateReply> requestRework(ExternalActor actor, UUID gateId,
            ExternalGateCommandController.ReworkRequest request, OperationGateway.Request<AcceptedGateReply> receipt) {
        var user = actor.requireUser();
        gates.requireGateView(actor, gateId);
        var kind = admission.requireDecisionAccess(gateId, user);
        return admission.acceptExternalRework(gateId, kind, reworkCommand(request), receipt, user);
    }

    private ReworkGateCommand reworkCommand(ExternalGateCommandController.ReworkRequest request) {
        if (request.instruction() == null || request.instruction().isBlank() || request.keepChanges() == null) {
            throw new ValidationException("Rework instruction and keep_changes are required");
        }
        if (request.reviewedArtifactVersionIds() != null) validateReviewed(request.reviewedArtifactVersionIds());
        return new ReworkGateCommand(request.expectedGateVersion(), request.comment(), request.instruction(),
                request.keepChanges(), request.sessionPolicy(), request.reviewedArtifactVersionIds(),
                request.reviewCommentsIncluded(), request.expectedDiscussionVersion(), request.manualInstruction(),
                request.selectedMessageIds(), request.selectedReviewSlotIds());
    }

    private void validateReviewed(List<UUID> versions) {
        if (versions.contains(null) || new HashSet<>(versions).size() != versions.size()) {
            throw new ValidationException("reviewed_artifact_version_ids must contain distinct UUIDs");
        }
    }

    public OperationGateway.Response<AcceptedGateReply> submitInput(ExternalActor actor, UUID gateId,
            ExternalGateCommandController.SubmitInputRequest request, OperationGateway.Request<AcceptedGateReply> receipt) {
        var user = actor.requireUser();
        var gate = gates.requireGateView(actor, gateId);
        if (gate.gateKind() != GateKind.HUMAN_INPUT) throw new ValidationException("Expected a human_input gate");
        if (request.expectedGateVersion() == null || request.expectedGateVersion() < 0
                || request.artifacts() == null || request.artifacts().isEmpty()) {
            throw new ValidationException("Expected gate version and nonempty artifacts are required");
        }
        var keys = new HashSet<String>();
        var paths = new HashSet<String>();
        var submitted = request.artifacts().stream().map(file -> {
            if (file == null || file.artifactKey() == null || file.artifactKey().isBlank()
                    || !"run".equals(file.scope()) || !relative(file.path())) {
                throw new ValidationException("Expected an artifact key, relative path and run scope");
            }
            if (!keys.add(file.artifactKey().trim()) || !paths.add(file.path())) {
                throw new ValidationException("Duplicate input artifact");
            }
            return new SubmittedArtifact(file.artifactKey(), file.path(), file.scope(), file.contentBase64());
        }).toList();
        return admission.acceptInput(gateId,
                new SubmitInputCommand(request.expectedGateVersion(), submitted, request.comment()), receipt, user);
    }

    public OperationGateway.Response<ExternalGateCommandController.Decision> answerClarification(
            ExternalActor actor, UUID gateId, ExternalGateCommandController.AnswerRequest request,
            OperationGateway.Request<ExternalGateCommandController.Decision> receipt) {
        var user = actor.requireUser();
        var version = request.expectedGateVersion();
        if (version == null || !version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0
                || request.answers() == null || !request.answers().isObject()) {
            throw new ValidationException("Expected a non-negative gate version and an answers object");
        }
        var requestId = requestId(receipt);
        return gateway.command(receipt, () -> {
            gates.requireGateView(actor, gateId);
            clarifications.requireAnswerAccess(gateId, user);
        }, () -> gateId, id -> {
            var decision = clarifications.answer(id, version.longValue(), requestId, request.answers(), user);
            return new OperationGateway.Response<>(200, new ExternalGateCommandController.Decision(
                    decision.gateId(), decision.decisionId(), decision.runStatus().name()));
        });
    }

    public OperationGateway.Response<ReviewStatus> startReview(ExternalActor actor, UUID gateId,
            StartRequest request, OperationGateway.Request<ReviewStatus> receipt) {
        var user = actor.requireUser();
        checkLength(request.comment());
        var version = request.expectedGateVersion();
        var verdict = request.initialVerdict() == null ? GateReviewVerdict.APPROVE : request.initialVerdict();
        var rework = request.rework();
        if (version == null || version < 0 || (verdict == GateReviewVerdict.REWORK) != (rework != null)) {
            throw new ValidationException("Expected a gate version and rework only for initial REWORK");
        }
        var nested = rework == null ? null : reworkCommand(new ExternalGateCommandController.ReworkRequest(
                version, request.comment(), rework.instruction(), rework.keepChanges(), rework.sessionPolicy(),
                rework.reviewedArtifactVersionIds(), rework.reviewCommentsIncluded(), rework.expectedDiscussionVersion(),
                rework.manualInstruction(), rework.selectedMessageIds(), rework.selectedReviewSlotIds()));
        var command = new StartGateReviewCommand(version, verdict, request.comment(), nested, requestId(receipt));
        return reviewReceipt(receipt, () -> {
            gates.requireGateView(actor, gateId);
            reviews.requireStartAccess(gateId, user);
        }, () -> new OperationGateway.Response<>(200, snapshot(reviews.startReview(gateId, command, user))));
    }

    public OperationGateway.Response<VoteReply> vote(ExternalActor actor, UUID gateId,
            DecisionRequest request, OperationGateway.Request<VoteReply> receipt) {
        var user = actor.requireUser();
        checkLength(request.comment());
        if (request.expectedCycleVersion() == null || request.expectedCycleVersion() < 0 || request.verdict() == null) {
            throw new ValidationException("Expected a cycle version and a verdict");
        }
        return reviewReceipt(receipt, () -> {
            gates.requireGateView(actor, gateId);
            reviews.requireReviewerRole(gateId, request.reviewerRole(), user);
        }, () -> {
            var role = reviews.requireReviewerRole(gateId, request.reviewerRole(), user);
            var command = new SubmitGateReviewDecisionCommand(request.expectedCycleVersion(), role, request.verdict(),
                    request.comment(), requestId(receipt));
            var owned = reviews.acceptOwnedReviewDecision(gateId, command, user);
            if (owned.isPresent()) {
                var response = owned.orElseThrow();
                var result = response.body();
                var accepted = result.accepted();
                return new OperationGateway.Response<>(response.status(), accepted == null
                        ? new VoteReply(snapshot(result.review()), null)
                        : new VoteReply(null, new Accepted(accepted.gateId(), accepted.runId(), true)));
            }
            return new OperationGateway.Response<>(200, new VoteReply(snapshot(reviews.reviewDecision(gateId, command, user)), null));
        });
    }

    private ReviewStatus snapshot(GateReviewStateViewResult view) {
        var state = view.state();
        return new ReviewStatus(state.gateId(), state.runId(), state.phase().name(), state.gateVersion(),
                state.cycle().version());
    }

    public Discussion discussion(ExternalActor actor, UUID gateId, String cursor, int limit) {
        gates.requireGateView(actor, gateId);
        var discussion = reviews.readDiscussion(gateId, actor.requireUser());
        var ordered = discussion.comments().stream().sorted(Comparator.comparing(GateReviewCommentResult::createdAt)
                .thenComparing(item -> item.id().toString())).toList();
        var page = ExternalPage.of(mapper, actor, "review-comments/" + gateId, discussion.discussionVersion(),
                limit, cursor, ordered, item -> String.format(java.util.Locale.ROOT, "%019d/%09d/%s",
                        item.createdAt().getEpochSecond(), item.createdAt().getNano(), item.id()));
        return new Discussion(discussion.discussionVersion(),
                page.items().stream().map(ThreadView::of).toList(), page.nextCursor());
    }

    public OperationGateway.Response<ThreadView> comment(ExternalActor actor, UUID gateId, CommentRequest request,
            OperationGateway.Request<ThreadView> receipt) {
        var user = actor.requireUser();
        checkLength(request.body());
        if (request.body() == null || request.body().isBlank()) {
            throw new ValidationException("Review body must be nonempty and at most 16 KiB (16384 bytes)");
        }
        validateSelection(request);
        return reviewReceipt(receipt, () -> {
            gates.requireGateView(actor, gateId);
            reviews.requireCommentAccess(gateId, request.reviewerRole(), user);
        }, () -> {
            var comment = reviews.createConfirmedComment(gateId, request.command(requestId(receipt)), user);
            return new OperationGateway.Response<>(200, ThreadView.of(comment));
        });
    }

    private static void checkLength(String text) {
        if (text != null && text.getBytes(UTF_8).length > 16 * 1024) {
            throw new ValidationException("Review text exceeds 16 KiB (16384 bytes UTF-8)");
        }
    }

    private void validateSelection(CommentRequest request) {
        var range = request.range();
        boolean git = request.repositoryAlias() != null || request.filePath() != null || request.diffSide() != null
                || request.baseSha() != null || request.headSha() != null;
        var artifact = request.artifactContext();
        if (!git && artifact == null && range == null && request.selectedText() == null) return;
        if (git == (artifact != null) || range == null || request.selectedText() == null || request.selectedText().isEmpty()
                || range.startLine() == null || range.startColumn() == null || range.endLine() == null || range.endColumn() == null
                || range.startLine() <= 0 || range.endLine() < range.startLine() || range.startColumn() <= 0
                || range.endColumn() <= 0 || range.startLine().equals(range.endLine()) && range.endColumn() <= range.startColumn()) {
            throw new ValidationException("Provide one complete line selection");
        }
        if (git && (!relative(request.repositoryAlias()) || request.repositoryAlias().contains("/") || !relative(request.filePath())
                || !("HEAD".equals(request.diffSide()) || "BASE".equals(request.diffSide()))
                || request.baseSha() == null || request.baseSha().isBlank() || request.headSha() == null || request.headSha().isBlank())) {
            throw new ValidationException("Use repository, path, side and revisions from the gate diff");
        }
        if (artifact != null && (!relative(artifact.workspacePath()) || artifact.contentSha256() == null
                || !artifact.contentSha256().matches("[0-9a-f]{64}"))) {
            throw new ValidationException("Use the workspace path and checksum from the gate diff");
        }
    }

    // Review commands store their own receipts under the derived request ID. Keep their workflow locks and
    // worker confirmations outside the HTTP receipt transaction, including recovery after a lost response.
    private <T> OperationGateway.Response<T> reviewReceipt(OperationGateway.Request<T> receipt,
            Runnable access, Supplier<OperationGateway.Response<T>> execute) {
        return gateway.commandPrepared(receipt, access, execute, result -> result, (result, prepared) -> result);
    }

    // The interceptor already scopes the HTTP key to this credential's immutable ID.
    static UUID requestId(OperationGateway.Request<?> receipt) {
        return UUID.nameUUIDFromBytes((receipt.scope() + ":" + receipt.key()).getBytes(UTF_8));
    }

    private boolean relative(String path) {
        if (path == null || path.isBlank() || path.contains("\\") || path.contains(":")) return false;
        try {
            var candidate = Path.of(path);
            return !candidate.isAbsolute() && !candidate.startsWith("..") && candidate.normalize().equals(candidate)
                    && candidate.toString().equals(path);
        } catch (InvalidPathException invalid) {
            return false;
        }
    }
}
