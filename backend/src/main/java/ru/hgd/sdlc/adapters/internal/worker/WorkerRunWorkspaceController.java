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
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunWorkspaceController {
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final RunWorkerQueueRepository queue;
    private final ExecutionQueryUseCase queries;
    private final ExecutionCommandUseCase commands;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionGateReviewUseCase reviews;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;

    public WorkerRunWorkspaceController(ObjectProvider<WorkerRegistrationSession> registration,
            RunWorkerQueueRepository queue, ExecutionQueryUseCase queries, ExecutionCommandUseCase commands,
            ObjectProvider<RunActivityRegistry> activities, ExecutionGateInstanceRepository gates,
            ExecutionGateReviewUseCase reviews, ObjectProvider<OwnedRunDispatcher> dispatcher) {
        this.registration = registration;
        this.queue = queue;
        this.queries = queries;
        this.commands = commands;
        this.activities = activities;
        this.gates = gates;
        this.reviews = reviews;
        this.dispatcher = dispatcher;
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "{operation:tree|changes|diff|file|file-raw|artifact|node-log|gate-changes|gate-diff}")
    ResponseEntity<?> read(@PathVariable UUID runId, @PathVariable String operation, @RequestBody WorkerRunWorkspaceRequest request,
            @AuthenticationPrincipal User actor) {
        if (findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        return ResponseEntity.ok(switch (operation) {
            case "tree" -> queries.findRunCodeTree(runId, request.path(), actor);
            case "changes" -> queries.findRunCodeChanges(runId, actor);
            case "diff" -> queries.findRunFileDiff(runId, request.path(), actor);
            case "file" -> queries.findRunFileContent(runId, request.path(), actor);
            case "file-raw" -> queries.findRunRawFile(runId, request.path(), actor);
            case "gate-changes" -> queries.findGateChanges(requireOwnedGate(runId, request.requireItemId()), actor, null);
            case "gate-diff" -> queries.findGateDiff(requireOwnedGate(runId, request.requireItemId()), request.path(),
                    request.reviewHeadSha(), actor, null);
            case "artifact" -> queries.findArtifactContent(runId, request.requireItemId(), actor, null);
            case "node-log" -> queries.findNodeLog(runId, request.requireItemId(), request.offset() == null ? 0 : request.offset(),
                    request.source() == null ? NodeLogSource.STDOUT : request.source(), actor, null);
            default -> throw new ValidationException("Unknown workspace operation");
        });
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "save-file")
    ResponseEntity<SaveRunFileResult> saveFile(@PathVariable UUID runId, @RequestBody WorkerRunFileEditRequest request,
            @AuthenticationPrincipal User actor) {
        if (findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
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
        if (findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        if (request.gateId() == null) {
            throw new ValidationException("A Gate ID is required");
        }
        UUID gateId = requireOwnedGate(runId, request.gateId());
        return ResponseEntity.ok(new WorkerGateContextRequest.Confirmation(
                reviews.confirmCommentContext(gateId, request.selection(), actor)));
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry")
    ResponseEntity<Void> retry(@PathVariable UUID runId, @RequestBody WorkerRunRetryRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = owned.get().fence();
        if (request.expectedRunVersion() == null) {
            throw new ValidationException("The expected Run version is required");
        }
        if (owned.get().status() != RunStatus.FAILED || work.resourceVersion() != request.expectedRunVersion()) {
            throw new ConflictException("Run changed before manual retry");
        }
        withWriter(runId, () -> commands.retryOwnedRun(work, actor));
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        return ResponseEntity.noContent().build();
    }

    private <T> T withWriter(UUID runId, Supplier<T> action) {
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        try (var writer = writers.enterWriter(runId)) {
            return action.get();
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
    }

    private Optional<OwnedRun> findOwnedRun(UUID runId, String workerId, UUID incarnationId, User actor) {
        if (actor == null) {
            throw new AccessDeniedException("A user credential is required for worker I/O");
        }
        if (workerId == null || workerId.isBlank() || incarnationId == null) {
            throw new ValidationException("Worker identity is required");
        }
        var session = registration.getIfAvailable();
        if (session == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        var identity = new Identity(workerId, incarnationId);
        return identity.equals(session.identity()) && session.canAccessOwnedWorkspace()
                ? queue.findOwnedRun(identity, runId) : Optional.empty();
    }

    private UUID requireOwnedGate(UUID runId, UUID gateId) {
        if (gates.findRunIdByGateId(gateId).filter(runId::equals).isEmpty()) {
            throw new NotFoundException("Gate not found: " + gateId);
        }
        return gateId;
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
