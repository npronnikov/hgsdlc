package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.domain.shared.ValidationException;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
