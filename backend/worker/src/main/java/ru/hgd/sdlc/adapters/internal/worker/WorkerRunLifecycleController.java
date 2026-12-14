package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunLifecycleController {
    private final WorkerRunAccess access;
    private final WorkerRunControlService control;

    public WorkerRunLifecycleController(WorkerRunAccess access, WorkerRunControlService control) {
        this.access = access;
        this.control = control;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "recover")
    ResponseEntity<Void> recover(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        control.recover(owned.get(), request.expectedRunVersion(), actor);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "resume")
    ResponseEntity<Void> resume(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        if (!control.resume(owned.get(), request.expectedRunVersion(), actor)) return staleOwner();
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry")
    ResponseEntity<Void> retry(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        control.retry(owned.get(), request.expectedRunVersion(), actor);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry-publish")
    ResponseEntity<Void> retryPublish(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        control.retryPublish(owned.get(), request.expectedRunVersion(), actor);
        return ResponseEntity.noContent().build();
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
