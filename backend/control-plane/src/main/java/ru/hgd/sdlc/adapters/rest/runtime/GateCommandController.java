package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.in.GateCommandStatusUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateReadViews;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateCommandStatusResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class GateCommandController {
    private final GateCommandUseCase admission;
    private final AuthorizationService authorization;
    private final GateCommandStatusUseCase statusReader;
    private final GateReadViews gateReads;
    private final RuntimeReadMapper mapper;

    public GateCommandController(GateCommandUseCase admission, AuthorizationService authorization,
                                 GateCommandStatusUseCase statusReader, GateReadViews gateReads,
                                 ObjectMapper objectMapper) {
        this.admission = admission;
        this.authorization = authorization;
        this.statusReader = statusReader;
        this.gateReads = gateReads;
        this.mapper = new RuntimeReadMapper(objectMapper);
    }

    @GetMapping("/runs/{runId}/gates")
    public List<RuntimeController.GateSummaryResponse> listGates(@PathVariable UUID runId,
            @AuthenticationPrincipal User user) {
        var run = authorization.requireRunViewSnapshot(runId, user);
        return gateReads.findGatesWithChatViews(runId).stream()
                .map(item -> new ru.hgd.sdlc.application.execution.result.RuntimeViews.GateChatView(
                        authorization.visibleGate(item.gate(), run, user), item.chatConversationId(), item.chatTitle()))
                .map(mapper::toGateSummaryResponse).toList();
    }

    @GetMapping("/runs/{runId}/gates/current")
    public RuntimeController.GateSummaryResponse currentGate(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        var run = authorization.requireRunViewSnapshot(runId, user);
        return gateReads.findCurrentGateView(runId).map(gate -> authorization.visibleGate(gate, run, user)).map(mapper::toGateSummaryResponse).orElse(null);
    }

    @GetMapping("/gates/inbox")
    public List<RuntimeController.GateSummaryResponse> gateInbox(@AuthenticationPrincipal User user) {
        return gateReads.findGateInboxViews(user).stream().map(mapper::toGateSummaryResponse).toList();
    }

    @GetMapping("/runtime/gates/{gateId}/permissions")
    public InputGatePermissionsResponse inputGatePermissions(@PathVariable UUID gateId,
            @AuthenticationPrincipal User user) {
        var result = gateReads.findInputGatePermissions(gateId, user);
        var permissions = result.permissions();
        return new InputGatePermissionsResponse(result.gateId(), result.runId(),
                result.gateKind().name().toLowerCase(Locale.ROOT), result.phase().name().toLowerCase(Locale.ROOT),
                result.gateVersion(), new InputGatePermissionsResponse.Permissions(permissions.canViewCode(),
                        permissions.canSubmit(), permissions.canRework(), permissions.canComment()));
    }

    @GetMapping("/gates/{gateId}/commands/{commandId}")
    public GateCommandStatusResult commandStatus(@PathVariable UUID gateId, @PathVariable UUID commandId,
                                                  @AuthenticationPrincipal User user) {
        return statusReader.find(gateId, commandId, user);
    }

    @PostMapping("/gates/{gateId}/submit-input")
    public ResponseEntity<AcceptedGateReply> submitInput(@PathVariable UUID gateId,
            @RequestBody SubmitInputRequest request, @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user) {
        authorization.requireGateRespondSnapshot(gateId, user);
        var artifacts = request.artifacts() == null ? List.<SubmittedArtifact>of() : request.artifacts().stream()
                .map(artifact -> new SubmittedArtifact(artifact.artifactKey(), artifact.path(), artifact.scope(),
                        artifact.contentBase64())).toList();
        return reply(admission.acceptInput(gateId,
                new SubmitInputCommand(request.expectedGateVersion(), artifacts, request.comment()), key, user));
    }

    @PostMapping({"/gates/{gateId}/approve", "/runtime/gates/{gateId}/approve"})
    public ResponseEntity<AcceptedGateReply> approve(@PathVariable UUID gateId,
            @RequestBody ApproveRequest request, @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user) {
        if (admission.requireDecisionAccess(gateId, user) != GateKind.HUMAN_APPROVAL) {
            throw new ValidationException("Gate is not human_approval");
        }
        return reply(admission.acceptApproval(gateId,
                new ApproveGateCommand(request.expectedGateVersion(), request.comment(), request.reviewedArtifactVersionIds()),
                key, user));
    }

    @PostMapping({"/gates/{gateId}/request-rework", "/runtime/gates/{gateId}/request-rework"})
    public ResponseEntity<AcceptedGateReply> requestRework(@PathVariable UUID gateId,
            @RequestBody ReworkRequest request, @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @AuthenticationPrincipal User user) {
        var kind = admission.requireDecisionAccess(gateId, user);
        var command = new ReworkGateCommand(request.expectedGateVersion(), request.comment(), request.instruction(),
                request.keepChanges(), request.sessionPolicy(), request.reviewedArtifactVersionIds(),
                request.reviewCommentsIncluded(), request.expectedDiscussionVersion(), request.manualInstruction(),
                request.selectedMessageIds(), request.selectedReviewSlotIds());
        return reply(admission.acceptRework(gateId, kind, command, key, user));
    }

    private static ResponseEntity<AcceptedGateReply> reply(OperationGateway.Response<AcceptedGateReply> response) {
        return ResponseEntity.status(response.status()).body(response.body());
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record InputGatePermissionsResponse(UUID gateId, UUID runId, String gateKind, String phase, long gateVersion,
            Permissions permissions) {
        @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
        public record Permissions(boolean canViewCode, boolean canSubmit, boolean canRework, boolean canComment) {}
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SubmitInputRequest(Long expectedGateVersion, List<ArtifactRequest> artifacts, String comment) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ArtifactRequest(String artifactKey, String path, String scope, String contentBase64) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ApproveRequest(Long expectedGateVersion, String comment, List<UUID> reviewedArtifactVersionIds) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReworkRequest(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
            String sessionPolicy, List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded,
            String expectedDiscussionVersion, String manualInstruction, List<UUID> selectedMessageIds,
            List<UUID> selectedReviewSlotIds) {}
}
