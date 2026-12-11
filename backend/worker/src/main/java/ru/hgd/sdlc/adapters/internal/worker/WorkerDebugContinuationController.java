package ru.hgd.sdlc.adapters.internal.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerDebugContinuationController {
    private static final Logger log = LoggerFactory.getLogger(WorkerDebugContinuationController.class);

    private final WorkerRunAccess access;
    private final AuthorizationService authorization;
    private final ExecutionDebugContinuationQueryUseCase queries;
    private final ExecutionDebugContinuationUseCase commands;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;

    public WorkerDebugContinuationController(WorkerRunAccess access, AuthorizationService authorization,
            ExecutionDebugContinuationQueryUseCase queries, ExecutionDebugContinuationUseCase commands,
            ObjectProvider<RunActivityRegistry> activities, ObjectProvider<OwnedRunDispatcher> dispatcher) {
        this.access = access;
        this.authorization = authorization;
        this.queries = queries;
        this.commands = commands;
        this.activities = activities;
        this.dispatcher = dispatcher;
    }

    @PostMapping(WorkerDebugContinuationRequest.PATH + "options")
    ResponseEntity<DebugContinuationOptionsResult> options(@PathVariable UUID runId,
            @RequestBody WorkerDebugContinuationRequest.Options request, @AuthenticationPrincipal User actor) {
        if (findOwnedRun(runId, request, actor).isEmpty()) {
            return staleOwner();
        }
        return ResponseEntity.ok(queries.options(requireRights(runId, actor), request.nodeId()));
    }

    @PostMapping(WorkerDebugContinuationRequest.PATH + "continue")
    ResponseEntity<DebugContinuationOperation> continueRun(@PathVariable UUID runId,
            @RequestBody WorkerDebugContinuationRequest.Continue request, @RequestHeader("Idempotency-Key") String requestKey,
            @AuthenticationPrincipal User actor) {
        if (request.checkpointExecutionId() == null || request.expectedDraftVersion() == null
                || request.expectedRunVersion() == null) {
            throw new ValidationException("INVALID_CONTINUATION_REQUEST");
        }
        return withWriter(runId, request, actor, owner -> commands.continueOwned(owner.fence(), owner.status(), requestKey,
                request.checkpointExecutionId(), request.expectedDraftVersion(), request.expectedRunVersion(), actor));
    }

    @PostMapping(WorkerDebugContinuationRequest.PATH + "retry")
    ResponseEntity<DebugContinuationOperation> retry(@PathVariable UUID runId,
            @RequestBody WorkerDebugContinuationRequest.Retry request, @AuthenticationPrincipal User actor) {
        if (request.operationId() == null) {
            throw new ValidationException("A debug continuation operation ID is required");
        }
        return withWriter(runId, request, actor,
                owner -> commands.retryOwned(owner.fence(), owner.status(), request.operationId(), actor));
    }

    private ResponseEntity<DebugContinuationOperation> withWriter(UUID runId,
            WorkerDebugContinuationRequest.Destination request, User actor, Function<OwnedRun, DebugContinuationOperation> action) {
        var found = findOwnedRun(runId, request, actor);
        if (found.isEmpty()) {
            return staleOwner();
        }
        requireRights(runId, actor);
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        var owner = found.get();
        DebugContinuationOperation operation;
        try (var writer = owner.status() == RunStatus.CANCELLED
                ? writers.enterAfterCancellation(runId, () -> findOwnedRun(runId, request, actor).filter(owner::equals).isPresent())
                : writers.enterWhenIdle(runId)) {
            operation = action.apply(owner);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("RUN_ACTIVE");
        } catch (RunWorkerUnavailableException stale) {
            return staleOwner();
        }
        if (operation.status() == DebugContinuationStatus.NEEDS_DISPATCH || operation.status() == DebugContinuationStatus.COMMITTED) {
            var destination = new Identity(owner.fence().workerId(), owner.fence().incarnationId());
            try {
                dispatcher.ifAvailable(local -> local.wake(destination, runId));
            } catch (RuntimeException failure) {
                log.warn("Could not wake Run {} after debug continuation", runId, failure);
            }
        }
        return ResponseEntity.ok(operation);
    }

    private Optional<OwnedRun> findOwnedRun(UUID runId, WorkerDebugContinuationRequest.Destination request, User actor) {
        return access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
    }

    private RunEntity requireRights(UUID runId, User actor) {
        RunEntity run = authorization.requireRunOperate(runId, actor);
        authorization.requireCatalogEdit(actor);
        return run;
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
