package ru.hgd.sdlc.adapters.rest.external;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class ExternalGateCommands {
    private final ExternalGateQueryService gates;
    private final GateCommandUseCase admission;
    private final ExecutionClarificationUseCase clarifications;
    private final OperationGateway gateway;

    public ExternalGateCommands(ExternalGateQueryService gates, GateCommandUseCase admission,
                                ExecutionClarificationUseCase clarifications, OperationGateway gateway) {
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
        if (request.instruction() == null || request.instruction().isBlank() || request.keepChanges() == null) {
            throw new ValidationException("Rework instruction and keep_changes are required");
        }
        if (request.reviewedArtifactVersionIds() != null) validateReviewed(request.reviewedArtifactVersionIds());
        var command = new ReworkGateCommand(request.expectedGateVersion(), request.comment(), request.instruction(),
                request.keepChanges(), request.sessionPolicy(), request.reviewedArtifactVersionIds(),
                request.reviewCommentsIncluded(), request.expectedDiscussionVersion(), request.manualInstruction(),
                request.selectedMessageIds(), request.selectedReviewSlotIds());
        return admission.acceptExternalRework(gateId, kind, command, receipt, user);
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
