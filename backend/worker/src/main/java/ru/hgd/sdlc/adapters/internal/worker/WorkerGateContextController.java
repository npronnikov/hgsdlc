package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerGateContextController {
    private final WorkerRunAccess access;
    private final GateReviewCommentService comments;

    public WorkerGateContextController(WorkerRunAccess access, GateReviewCommentService comments) {
        this.access = access;
        this.comments = comments;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "confirm-gate-context")
    ResponseEntity<WorkerGateContextRequest.Confirmation> confirmGateContext(@PathVariable UUID runId,
            @RequestBody WorkerGateContextRequest request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return ResponseEntity.status(503)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
        if (request.gateId() == null) {
            throw new ValidationException("A Gate ID is required");
        }
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        try {
            return ResponseEntity.ok(new WorkerGateContextRequest.Confirmation(
                    comments.confirmContext(gateId, request.selection(), actor)));
        } catch (RunWorkerUnavailableException failure) {
            if (request.selection() != null && request.selection().visualContext() != null) {
                return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
            }
            throw failure;
        }
    }
}
