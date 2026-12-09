package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceController {
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final RunWorkerQueueRepository queue;
    private final ExecutionQueryUseCase queries;

    public WorkerRunWorkspaceController(ObjectProvider<WorkerRegistrationSession> registration,
            RunWorkerQueueRepository queue, ExecutionQueryUseCase queries) {
        this.registration = registration;
        this.queue = queue;
        this.queries = queries;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "{operation:tree|changes|diff|file|file-raw|artifact|node-log}")
    ResponseEntity<?> read(@PathVariable UUID runId, @PathVariable String operation, @RequestBody WorkerRunWorkspaceRequest request,
            @AuthenticationPrincipal User actor) {
        if (actor == null) {
            throw new AccessDeniedException("A user credential is required for worker I/O");
        }
        if (request.workerId() == null || request.workerId().isBlank() || request.incarnationId() == null) {
            throw new ValidationException("Worker identity is required");
        }
        var session = registration.getIfAvailable();
        if (session == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        var identity = request.identity();
        if (!identity.equals(session.identity()) || !session.canServeOwnedReads()
                || queue.findOwnedRun(identity, runId).isEmpty()) {
            return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
        return ResponseEntity.ok(switch (operation) {
            case "tree" -> queries.findRunCodeTree(runId, request.path(), actor);
            case "changes" -> queries.findRunCodeChanges(runId, actor);
            case "diff" -> queries.findRunFileDiff(runId, request.path(), actor);
            case "file" -> queries.findRunFileContent(runId, request.path(), actor);
            case "file-raw" -> queries.findRunRawFile(runId, request.path(), actor);
            case "artifact" -> queries.findArtifactContent(runId, request.requireItemId(), actor, null);
            case "node-log" -> queries.findNodeLog(runId, request.requireItemId(), request.offset() == null ? 0 : request.offset(),
                    request.source() == null ? NodeLogSource.STDOUT : request.source(), actor, null);
            default -> throw new ValidationException("Unknown workspace operation");
        });
    }
}
