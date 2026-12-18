package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;

import java.util.UUID;

@RestController
public class RunContinuationController {
    private final RunContinuationUseCase continuation;
    private final RuntimeReadViews runs;
    private final RuntimeReadMapper mapper;
    private final AuthorizationService authorization;
    private final RunFailureSnapshotAvailability snapshots;

    public RunContinuationController(RunContinuationUseCase continuation, RuntimeReadViews runs,
            ObjectMapper objectMapper, AuthorizationService authorization, RunFailureSnapshotAvailability snapshots) {
        this.continuation = continuation;
        this.runs = runs;
        this.mapper = new RuntimeReadMapper(objectMapper);
        this.authorization = authorization;
        this.snapshots = snapshots;
    }

    @PostMapping("/api/runs/{runId}/resume")
    public RuntimeController.RunResponse resume(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader) {
        return response(continuation.resumeRun(runId, user, authorizationHeader), user);
    }

    @PostMapping("/api/runs/{runId}/recover")
    public RuntimeController.RunResponse recover(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader) {
        return response(continuation.recoverCrashedRun(runId, user, authorizationHeader), user);
    }

    @PostMapping("/api/runs/{runId}/retry")
    public RuntimeController.RunResponse retry(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader) {
        return response(continuation.retryRunAndDispatch(runId, user, authorizationHeader), user);
    }

    @PostMapping("/api/runs/{runId}/publish/retry")
    public RuntimeController.RunResponse retryPublish(@PathVariable UUID runId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader) {
        return response(continuation.retryPublish(runId, user, authorizationHeader), user);
    }

    private RuntimeController.RunResponse response(RunView run, User user) {
        var gate = runs.findCurrentGateView(run.id()).orElse(null);
        var team = authorization.resolveProjectTeamRef(run.projectId());
        var repositories = runs.findRepositoryViews(run.id());
        return mapper.toRunResponse(run, gate, team.teamId(), team.teamName(), repositories,
                runs.retryableNodeErrorCodes(), authorization.isPlatformOperator(user),
                snapshots.failureSnapshotAvailabilityForResponse(run, repositories, null, false));
    }
}
