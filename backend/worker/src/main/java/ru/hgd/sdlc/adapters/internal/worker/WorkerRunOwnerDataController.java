package ru.hgd.sdlc.adapters.internal.worker;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.runtime.NodeLogHttpOutput;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunOwnerDataController {
    private final WorkerRunAccess access;
    private final RunOwnerDataQueryUseCase queries;

    public WorkerRunOwnerDataController(WorkerRunAccess access, RunOwnerDataQueryUseCase queries) {
        this.access = access;
        this.queries = queries;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "node-log-stream")
    void streamNodeLog(@PathVariable UUID runId, @RequestBody WorkerRunWorkspaceRequest request,
            @AuthenticationPrincipal User actor, HttpServletResponse response) throws IOException {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            response.setStatus(503);
            response.setHeader(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE);
            return;
        }
        if (!queries.tryStreamNodeLog(runId, request.requireItemId(), request.offset() == null ? 0 : request.offset(),
                request.source() == null ? NodeLogSource.STDOUT : request.source(), actor, null, new NodeLogHttpOutput(response))) {
            response.setStatus(HttpServletResponse.SC_NOT_IMPLEMENTED);
        }
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "{operation:artifact|node-log|gate-changes|gate-diff|pr-states}")
    ResponseEntity<?> read(@PathVariable UUID runId, @PathVariable String operation, @RequestBody WorkerRunWorkspaceRequest request,
            @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return ResponseEntity.status(503)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
        return ResponseEntity.ok(switch (operation) {
            case "artifact" -> queries.findArtifactContent(runId, request.requireItemId(), actor, null);
            case "node-log" -> queries.findNodeLog(runId, request.requireItemId(), request.offset() == null ? 0 : request.offset(),
                    request.source() == null ? NodeLogSource.STDOUT : request.source(), actor, null);
            case "gate-changes" -> queries.findGateChanges(access.requireOwnedGate(runId, request.requireItemId()), actor, null);
            case "gate-diff" -> queries.findGateDiff(access.requireOwnedGate(runId, request.requireItemId()), request.path(),
                    request.reviewHeadSha(), actor, null);
            case "pr-states" -> queries.findRunPrStates(runId, actor, null);
            default -> throw new ValidationException("Unknown workspace operation");
        });
    }
}
