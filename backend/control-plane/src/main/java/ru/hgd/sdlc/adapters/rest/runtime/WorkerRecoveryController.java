package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorRecoveryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.worker.operator-recovery-enabled", havingValue = "true")
public class WorkerRecoveryController {
    private final WorkerOperatorRecoveryUseCase recovery;
    private final AuthorizationService authorization;

    public WorkerRecoveryController(WorkerOperatorRecoveryUseCase recovery, AuthorizationService authorization) {
        this.recovery = recovery;
        this.authorization = authorization;
    }

    @PostMapping("/api/runtime/server-state/workers/recovery/confirm")
    public ServerStateController.WorkerRecoveryConfirmationResponse confirm(@RequestBody ConfirmRequest request,
            @AuthenticationPrincipal User user) {
        authorization.requirePlatformOperator(user, "Worker recovery requires platform operator access");
        var saved = recovery.confirm(request.workerId(), request.incarnationId(), request.predecessorIncarnationId(),
                request.comment(), user.getId(), user.getDisplayName());
        return new ServerStateController.WorkerRecoveryConfirmationResponse(saved.predecessorIncarnationId(),
                saved.volumeId(), saved.comment(), saved.actorName(), saved.confirmedAt());
    }

    public record ConfirmRequest(@JsonProperty("worker_id") String workerId,
                                 @JsonProperty("incarnation_id") UUID incarnationId,
                                 @JsonProperty("predecessor_incarnation_id") UUID predecessorIncarnationId,
                                 @JsonProperty("comment") String comment) {}
}
