package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceWriteController {
    private final WorkerRunAccess access;
    private final RunFileEditUseCase edits;
    private final ObjectProvider<RunActivityRegistry> activities;

    public WorkerRunWorkspaceWriteController(WorkerRunAccess access, RunFileEditUseCase edits,
            ObjectProvider<RunActivityRegistry> activities) {
        this.access = access;
        this.edits = edits;
        this.activities = activities;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "save-file")
    ResponseEntity<SaveRunFileResult> saveFile(@PathVariable UUID runId, @RequestBody WorkerRunFileEditRequest request,
            @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return ResponseEntity.status(503)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
        if (request.content() == null) {
            throw new ValidationException("content is required");
        }
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        try (var writer = writers.enterWriter(runId)) {
            return ResponseEntity.ok(edits.saveRunFile(runId, request.path(), request.content(), request.baseHash(), actor));
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
    }
}
