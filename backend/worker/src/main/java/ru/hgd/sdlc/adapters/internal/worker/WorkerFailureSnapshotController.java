package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;
import java.util.function.Function;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerFailureSnapshotController {
    private final WorkerRunAccess access;
    private final AuthorizationViews authorization;
    private final FailureSnapshotService snapshots;
    private final ObjectProvider<RunActivityRegistry> activities;

    public WorkerFailureSnapshotController(WorkerRunAccess access, AuthorizationViews authorization,
                                           FailureSnapshotService snapshots, ObjectProvider<RunActivityRegistry> activities) {
        this.access = access;
        this.authorization = authorization;
        this.snapshots = snapshots;
        this.activities = activities;
    }

    @PostMapping(WorkerFailureSnapshotRequest.PATH + "availability")
    ResponseEntity<Boolean> availability(@PathVariable UUID runId, @RequestBody WorkerFailureSnapshotRequest request,
                                         @AuthenticationPrincipal User actor) {
        var owner = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owner.isEmpty()) {
            return staleOwner();
        }
        authorization.requireRunViewSnapshot(runId, actor);
        return ResponseEntity.ok(snapshots.availabilityOwned(runId));
    }

    @PostMapping(WorkerFailureSnapshotRequest.PATH + "capture")
    ResponseEntity<CaptureFailureSnapshotOutcome> capture(@PathVariable UUID runId,
            @RequestBody WorkerFailureSnapshotRequest request, @RequestHeader("Idempotency-Key") String requestKey,
            @AuthenticationPrincipal User actor) {
        return withWriter(runId, request, actor,
                owner -> snapshots.captureOwned(owner, requestKey, request.branch(), actor.getUsername()));
    }

    @PostMapping(WorkerFailureSnapshotRequest.PATH + "retry-push")
    ResponseEntity<FailureSnapshotResult> retryPush(@PathVariable UUID runId, @RequestBody WorkerFailureSnapshotRequest request,
                                                    @AuthenticationPrincipal User actor) {
        if (request.operationId() == null) {
            throw new ValidationException("A failure snapshot operation ID is required");
        }
        return withWriter(runId, request, actor,
                owner -> snapshots.retryPushOwned(owner, request.operationId(), actor.getUsername()));
    }

    private <T> ResponseEntity<T> withWriter(UUID runId, WorkerFailureSnapshotRequest request, User actor,
                                              Function<OwnedRun, T> action) {
        var owner = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owner.isEmpty()) {
            return staleOwner();
        }
        authorization.requireRunOperateSnapshot(runId, actor);
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        try (var writer = writers.enterWriter(runId)) {
            return ResponseEntity.ok(action.apply(owner.get()));
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        } catch (RunWorkerUnavailableException stale) {
            return staleOwner();
        }
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
