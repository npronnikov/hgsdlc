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
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedHumanTakeover;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;
import java.util.function.Supplier;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerTakeoverController {
    private final WorkerRunAccess access;
    private final OwnedHumanTakeover commands;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;

    public WorkerTakeoverController(WorkerRunAccess access, OwnedHumanTakeover commands,
            ObjectProvider<RunActivityRegistry> activities, ObjectProvider<OwnedRunDispatcher> dispatcher) {
        this.access = access;
        this.commands = commands;
        this.activities = activities;
        this.dispatcher = dispatcher;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-start")
    ResponseEntity<TakeoverResult> startTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Start request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        var result = withWriter(runId, () -> commands.start(owned.get().fence(), gateId, request.command(), actor));
        return ResponseEntity.ok(TakeoverResult.from(result));
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-complete")
    ResponseEntity<TakeoverResult> completeTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Complete request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        var work = owned.get().fence();
        var result = withWriter(runId, () -> commands.complete(work, gateId, request.command(), actor));
        if (result.run().getStatus() == RunStatus.QUEUED) {
            dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        }
        return ResponseEntity.ok(TakeoverResult.from(result));
    }

    private RunActivityRegistry requireWriters() {
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        return writers;
    }

    private <T> T withWriter(UUID runId, Supplier<T> action) {
        try (var writer = requireWriters().enterWriter(runId)) {
            return action.get();
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
