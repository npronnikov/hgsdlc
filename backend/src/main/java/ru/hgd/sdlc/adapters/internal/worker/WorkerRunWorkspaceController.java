package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceController {
    private final WorkerRunAccess access;
    private final ExecutionGateReviewUseCase reviews;

    public WorkerRunWorkspaceController(WorkerRunAccess access, ExecutionGateReviewUseCase reviews) {
        this.access = access;
        this.reviews = reviews;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "confirm-gate-context")
    ResponseEntity<WorkerGateContextRequest.Confirmation> confirmGateContext(@PathVariable UUID runId,
            @RequestBody WorkerGateContextRequest request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        if (request.gateId() == null) {
            throw new ValidationException("A Gate ID is required");
        }
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        return ResponseEntity.ok(new WorkerGateContextRequest.Confirmation(
                reviews.confirmCommentContext(gateId, request.selection(), actor)));
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
