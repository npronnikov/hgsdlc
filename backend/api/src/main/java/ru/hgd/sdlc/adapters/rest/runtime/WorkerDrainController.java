package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.WorkerOperatorDrainUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
public class WorkerDrainController {
    private final WorkerOperatorDrainUseCase workerDrain;
    private final AuthorizationService authorization;

    public WorkerDrainController(WorkerOperatorDrainUseCase workerDrain, AuthorizationService authorization) {
        this.workerDrain = workerDrain;
        this.authorization = authorization;
    }

    @PostMapping("/api/runtime/server-state/workers/drain")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void drain(@RequestBody DrainRequest request, @AuthenticationPrincipal User user) {
        authorization.requirePlatformOperator(user, "Worker drain requires platform operator access");
        workerDrain.request(request.workerId(), request.incarnationId());
    }

    @PostMapping("/api/runtime/server-state/workers/shutdown")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void shutdown(@RequestBody DrainRequest request, @AuthenticationPrincipal User user) {
        authorization.requirePlatformOperator(user, "Worker shutdown requires platform operator access");
        workerDrain.requestShutdown(request.workerId(), request.incarnationId(), user.getUsername());
    }

    public record DrainRequest(@JsonProperty("worker_id") String workerId,
                               @JsonProperty("incarnation_id") UUID incarnationId) {}
}
