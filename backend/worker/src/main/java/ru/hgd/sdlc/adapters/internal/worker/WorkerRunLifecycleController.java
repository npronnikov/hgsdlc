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
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.OwnedRunPublicationRetry;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerRunLifecycleController {
    private final WorkerRunAccess access;
    private final RunResumePolicy resumePolicy;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;
    private final OwnedRunCrashRecovery crashRecovery;
    private final OwnedRunManualRetry manualRetry;
    private final OwnedRunPublicationRetry publicationRetry;

    public WorkerRunLifecycleController(WorkerRunAccess access, RunResumePolicy resumePolicy,
            ObjectProvider<RunActivityRegistry> activities, ObjectProvider<OwnedRunDispatcher> dispatcher,
            OwnedRunCrashRecovery crashRecovery, OwnedRunManualRetry manualRetry,
            OwnedRunPublicationRetry publicationRetry) {
        this.access = access;
        this.resumePolicy = resumePolicy;
        this.activities = activities;
        this.dispatcher = dispatcher;
        this.crashRecovery = crashRecovery;
        this.manualRetry = manualRetry;
        this.publicationRetry = publicationRetry;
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
        resumePolicy.validateOwnedResume(work, actor);
        if (!local.wake(new Identity(work.workerId(), work.incarnationId()), runId)) {
            return staleOwner();
        }
        return ResponseEntity.noContent().build();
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
        try (var writer = requireWriters().enterWriter(runId)) {
            manualRetry.retry(work, actor);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(WorkerRunWorkspaceRequest.PATH + "retry-publish")
    ResponseEntity<Void> retryPublish(@PathVariable UUID runId, @RequestBody WorkerRunControlRequest request,
            @AuthenticationPrincipal User actor) {
        var owned = access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor);
        if (owned.isEmpty()) return staleOwner();
        var work = requireExpectedRun(owned.get(), request.expectedRunVersion());
        publicationRetry.retry(work, actor);
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), runId));
        return ResponseEntity.noContent().build();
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

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
