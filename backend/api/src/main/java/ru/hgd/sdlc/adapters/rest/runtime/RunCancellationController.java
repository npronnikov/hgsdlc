package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.UUID;

@RestController
public class RunCancellationController {
    private final ExecutionCancelUseCase cancellation;
    private final ExecutionRunReadUseCase runs;
    private final RuntimeReadMapper mapper;
    private final AuthorizationService authorization;
    private final RunFailureSnapshotAvailability snapshots;

    public RunCancellationController(ExecutionCancelUseCase cancellation, ExecutionRunReadUseCase runs,
            ObjectMapper objectMapper, AuthorizationService authorization, RunFailureSnapshotAvailability snapshots) {
        this.cancellation = cancellation;
        this.runs = runs;
        this.mapper = new RuntimeReadMapper(objectMapper);
        this.authorization = authorization;
        this.snapshots = snapshots;
    }

    @PostMapping("/api/runs/{runId}/cancel")
    public ResponseEntity<RuntimeController.RunResponse> cancelRun(@PathVariable UUID runId,
            @RequestBody(required = false) CancelRunRequest request, @AuthenticationPrincipal User user) {
        authorization.requireRunOperate(runId, user);
        var run = cancellation.cancelRun(runId, user, request == null ? null : request.comment());
        var gate = runs.findCurrentGate(runId).orElse(null);
        var team = authorization.resolveProjectTeamRef(run.getProjectId());
        var repositories = runs.findRunRepositories(runId);
        var response = mapper.toRunResponse(run, gate, team.teamId(), team.teamName(), repositories,
                runs.retryableNodeErrorCodes(), authorization.isPlatformOperator(user),
                snapshots.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
        return ResponseEntity.status(run.getStatus() == RunStatus.STOPPING ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(response);
    }

    /** Тело отмены необязательно; комментарий остаётся в аудите запуска и в журнале действий. */
    record CancelRunRequest(@JsonProperty("comment") String comment) {
    }
}
