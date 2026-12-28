package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotUseCase;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;

import java.util.List;
import java.util.UUID;

@RestController
public class FailureSnapshotController {
    private final RunFailureSnapshotUseCase snapshots;
    private final RuntimeReadViews runs;
    private final AuthorizationService authorizationService;

    public FailureSnapshotController(RunFailureSnapshotUseCase snapshots, RuntimeReadViews runs,
            AuthorizationService authorizationService) {
        this.snapshots = snapshots;
        this.runs = runs;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/api/runs/{runId}/failure-snapshots")
    public CaptureFailureSnapshotResponse createFailureSnapshot(@PathVariable UUID runId,
            @RequestParam(required = false) String branch,
            @RequestHeader("Idempotency-Key") String requestKey, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunOperateSnapshot(runId, user);
        var result = snapshots.capture(runId, requestKey, branch, actorId(user), authorization);
        return new CaptureFailureSnapshotResponse(result.kind().name().toLowerCase(java.util.Locale.ROOT),
                result.snapshot() == null ? null : FailureSnapshotResponse.from(result.snapshot()));
    }

    public record CaptureFailureSnapshotResponse(
            @JsonProperty("outcome") String outcome,
            @JsonProperty("snapshot") FailureSnapshotResponse snapshot
    ) {}

    @GetMapping("/api/runs/{runId}/failure-snapshots/availability")
    public FailureSnapshotAvailabilityResponse failureSnapshotAvailability(@PathVariable UUID runId,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        RunView run = authorizationService.requireRunViewSnapshot(runId, user);
        return new FailureSnapshotAvailabilityResponse(snapshots.isAvailable(run, runs.findRepositoryViews(runId), authorization));
    }

    public record FailureSnapshotAvailabilityResponse(boolean available) {}

    @GetMapping("/api/runs/{runId}/failure-snapshots/latest")
    public ResponseEntity<FailureSnapshotResponse> latestFailureSnapshot(@PathVariable UUID runId,
            @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return snapshots.findLatest(runId)
                .map(result -> ResponseEntity.ok(FailureSnapshotResponse.from(result)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/api/runs/{runId}/failure-snapshots/by-request/{requestKey}")
    public ResponseEntity<FailureSnapshotResponse> failureSnapshotByRequest(@PathVariable UUID runId,
            @PathVariable String requestKey, @AuthenticationPrincipal User user) {
        authorizationService.requireRunViewSnapshot(runId, user);
        return snapshots.findByRequest(runId, requestKey)
                .map(result -> ResponseEntity.ok(FailureSnapshotResponse.from(result)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/api/runs/{runId}/failure-snapshots/{operationId}/retry-push")
    public FailureSnapshotResponse retryFailureSnapshotPush(@PathVariable UUID runId,
            @PathVariable UUID operationId, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        authorizationService.requireRunOperateSnapshot(runId, user);
        return FailureSnapshotResponse.from(snapshots.retryPush(runId, operationId, actorId(user), authorization));
    }

    public record FailureSnapshotResponse(
            @JsonProperty("operation_id") UUID operationId,
            @JsonProperty("branch") String branch,
            @JsonProperty("status") String status,
            @JsonProperty("repositories") List<Repository> repositories
    ) {
        static FailureSnapshotResponse from(FailureSnapshotResult result) {
            return new FailureSnapshotResponse(result.operationId(), result.branch(),
                    result.status().name().toLowerCase(java.util.Locale.ROOT),
                    result.repositories().stream().map(Repository::from).toList());
        }

        public record Repository(
                @JsonProperty("alias") String alias,
                @JsonProperty("snapshot_sha") String snapshotSha,
                @JsonProperty("remote_sha") String remoteSha,
                @JsonProperty("push_status") String pushStatus,
                @JsonProperty("error_code") String errorCode
        ) {
            static Repository from(FailureSnapshotResult.RepositoryResult result) {
                return new Repository(result.alias(), result.snapshotSha(), result.remoteSha(),
                        result.pushStatus() == null ? null
                                : result.pushStatus().toLowerCase(java.util.Locale.ROOT), result.errorCode());
            }
        }
    }

    private String actorId(User user) {
        return user == null ? "system" : user.getUsername();
    }
}
