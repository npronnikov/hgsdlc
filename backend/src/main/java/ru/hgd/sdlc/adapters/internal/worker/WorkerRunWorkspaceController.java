package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;
import java.util.function.Supplier;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceController {
    private final WorkerRunAccess access;
    private final ExecutionQueryUseCase queries;
    private final ExecutionCommandUseCase commands;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ExecutionGateReviewUseCase reviews;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;
    private final OwnedRunCrashRecovery crashRecovery;

    public WorkerRunWorkspaceController(ObjectProvider<WorkerRegistrationSession> registration,
            RunWorkerQueueRepository queue, ExecutionQueryUseCase queries, ExecutionCommandUseCase commands,
            ObjectProvider<RunActivityRegistry> activities, ExecutionGateInstanceRepository gates,
            ExecutionGateReviewUseCase reviews, ObjectProvider<OwnedRunDispatcher> dispatcher, OwnedRunCrashRecovery crashRecovery) {
        this.access = new WorkerRunAccess(registration, queue, gates);
        this.queries = queries;
        this.commands = commands;
        this.activities = activities;
        this.reviews = reviews;
        this.dispatcher = dispatcher;
        this.crashRecovery = crashRecovery;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "{operation:tree|changes|diff|file|file-raw|artifact|node-log|gate-changes|gate-diff|pr-states}")
    ResponseEntity<?> read(@PathVariable UUID runId, @PathVariable String operation, @RequestBody WorkerRunWorkspaceRequest request,
            @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        return ResponseEntity.ok(switch (operation) {
            case "tree" -> queries.findRunCodeTree(runId, request.path(), actor);
            case "changes" -> queries.findRunCodeChanges(runId, actor);
            case "diff" -> queries.findRunFileDiff(runId, request.path(), actor);
            case "file" -> queries.findRunFileContent(runId, request.path(), actor);
            case "file-raw" -> queries.findRunRawFile(runId, request.path(), actor);
            case "gate-changes" -> queries.findGateChanges(access.requireOwnedGate(runId, request.requireItemId()), actor, null);
            case "gate-diff" -> queries.findGateDiff(access.requireOwnedGate(runId, request.requireItemId()), request.path(),
                    request.reviewHeadSha(), actor, null);
            case "pr-states" -> queries.findRunPrStates(runId, actor, null);
            case "artifact" -> queries.findArtifactContent(runId, request.requireItemId(), actor, null);
            case "node-log" -> queries.findNodeLog(runId, request.requireItemId(), request.offset() == null ? 0 : request.offset(),
                    request.source() == null ? NodeLogSource.STDOUT : request.source(), actor, null);
            default -> throw new ValidationException("Unknown workspace operation");
        });
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "save-file")
    ResponseEntity<SaveRunFileResult> saveFile(@PathVariable UUID runId, @RequestBody WorkerRunFileEditRequest request,
            @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        if (request.content() == null) {
            throw new ValidationException("content is required");
        }
        return withWriter(runId, () -> ResponseEntity.ok(
                commands.saveRunFile(runId, request.path(), request.content(), request.baseHash(), actor)));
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

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry")
    ResponseEntity<Void> retry(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = requireExpectedRun(owned.get(), request.expectedRunVersion());
        if (owned.get().status() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        withWriter(runId, () -> commands.retryOwnedRun(work, actor));
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "recover")
    ResponseEntity<Void> recover(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = requireExpectedRun(owned.get(), request.expectedRunVersion());
        if (owned.get().status() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        if (!crashRecovery.recover(work, actor, requireWriters())) {
            throw new ConflictException("Run changed during recovery");
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "resume")
    ResponseEntity<Void> resume(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = requireExpectedRun(owned.get(), request.expectedRunVersion());
        var local = dispatcher.getIfAvailable();
        if (local == null) {
            throw new RunWorkerUnavailableException("Worker dispatch is unavailable");
        }
        commands.validateOwnedResume(work, actor);
        if (!local.wake(new Identity(work.workerId(), work.incarnationId()), runId)) {
            return staleOwner();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry-publish")
    ResponseEntity<Void> retryPublish(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = requireExpectedRun(owned.get(), request.expectedRunVersion());
        commands.retryOwnedPublish(work, actor);
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-start")
    ResponseEntity<TakeoverResult> startTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Start request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        var result = withWriter(runId, () -> commands.startOwnedTakeover(owned.get().fence(), gateId, request.command(), actor));
        return ResponseEntity.ok(TakeoverResult.from(result));
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "takeover-complete")
    ResponseEntity<TakeoverResult> completeTakeover(@PathVariable UUID runId, @RequestBody WorkerTakeoverRequest.Complete request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        UUID gateId = access.requireOwnedGate(runId, request.gateId());
        var work = owned.get().fence();
        var result = withWriter(runId, () -> commands.completeOwnedTakeover(work, gateId, request.command(), actor));
        if (result.run().getStatus() == RunStatus.QUEUED) {
            dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        }
        return ResponseEntity.ok(TakeoverResult.from(result));
    }

    private RunWork requireExpectedRun(OwnedRun row, Long version) {
        if (version == null) {
            throw new ValidationException("The expected Run version is required");
        }
        if (row.fence().resourceVersion() != version) {
            throw new ConflictException("Run changed before the request was applied");
        }
        return row.fence();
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
