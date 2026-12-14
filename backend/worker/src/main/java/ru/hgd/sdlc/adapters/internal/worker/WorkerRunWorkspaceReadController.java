package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunWorkspaceQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceReadController {
    private final WorkerRunAccess access;
    private final RunWorkspaceQueryUseCase queries;

    public WorkerRunWorkspaceReadController(WorkerRunAccess access, RunWorkspaceQueryUseCase queries) {
        this.access = access;
        this.queries = queries;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "{operation:tree|changes|diff|file|file-raw}")
    ResponseEntity<?> read(@PathVariable UUID runId, @PathVariable String operation,
            @RequestBody WorkerRunWorkspaceRequest request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return ResponseEntity.status(503)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
        return ResponseEntity.ok(switch (operation) {
            case "tree" -> queries.findRunCodeTree(runId, request.path(), actor);
            case "changes" -> queries.findRunCodeChanges(runId, actor);
            case "diff" -> queries.findRunFileDiff(runId, request.path(), actor);
            case "file" -> queries.findRunFileContent(runId, request.path(), actor);
            case "file-raw" -> queries.findRunRawFile(runId, request.path(), actor);
            default -> throw new ValidationException("Unknown workspace operation");
        });
    }
}
