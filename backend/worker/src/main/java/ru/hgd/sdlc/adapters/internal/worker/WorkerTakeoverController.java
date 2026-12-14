package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.service.WorkerTakeoverActions;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerTakeoverController {
    private final WorkerRunAccess access;
    private final WorkerTakeoverActions commands;

    public WorkerTakeoverController(WorkerRunAccess access, WorkerTakeoverActions commands) {
        this.access = access;
        this.commands = commands;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-start")
    ResponseEntity<TakeoverResult> startTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Start request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        return ResponseEntity.ok(commands.start(owned.get().fence(), gateId, request.command(), actor));
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-complete")
    ResponseEntity<TakeoverResult> completeTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Complete request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        return ResponseEntity.ok(commands.complete(owned.get().fence(), gateId, request.command(), actor));
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
