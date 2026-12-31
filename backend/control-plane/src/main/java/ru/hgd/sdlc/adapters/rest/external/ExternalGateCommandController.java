package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonAnySetter;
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

    private ResponseEntity<Accepted> accepted(OperationGateway.Response<AcceptedGateReply> result) {
        return ResponseEntity.status(result.status())
                .body(new Accepted(result.body().gateId(), result.body().runId(), true));
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Accepted(UUID gateId, UUID runId, boolean accepted) {}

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
