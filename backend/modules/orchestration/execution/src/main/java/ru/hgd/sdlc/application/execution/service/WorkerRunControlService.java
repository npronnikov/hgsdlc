package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunResumePolicy;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class WorkerRunControlService {
    private final RunResumePolicy resumePolicy;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;
    private final OwnedRunCrashRecovery crashRecovery;
    private final OwnedRunManualRetry manualRetry;
    private final OwnedRunPublicationRetry publicationRetry;

    public WorkerRunControlService(RunResumePolicy resumePolicy, ObjectProvider<RunActivityRegistry> activities,
            ObjectProvider<OwnedRunDispatcher> dispatcher, OwnedRunCrashRecovery crashRecovery,
            OwnedRunManualRetry manualRetry, OwnedRunPublicationRetry publicationRetry) {
        this.resumePolicy = resumePolicy;
        this.activities = activities;
        this.dispatcher = dispatcher;
        this.crashRecovery = crashRecovery;
        this.manualRetry = manualRetry;
        this.publicationRetry = publicationRetry;
    }

    public void recover(OwnedRun owned, Long expectedVersion, User actor) {
        var work = requireExpectedRun(owned, expectedVersion);
        if (owned.status() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        if (!crashRecovery.recover(work, actor, requireWriters())) {
            throw new ConflictException("Run changed during recovery");
        }
    }

    public boolean resume(OwnedRun owned, Long expectedVersion, User actor) {
        var work = requireExpectedRun(owned, expectedVersion);
        var local = dispatcher.getIfAvailable();
        if (local == null) {
            throw new RunWorkerUnavailableException("Worker dispatch is unavailable");
        }
        resumePolicy.validateOwnedResume(work, actor);
        return local.wake(new Identity(work.workerId(), work.incarnationId()), work.runId());
    }

    public void retry(OwnedRun owned, Long expectedVersion, User actor) {
        var work = requireExpectedRun(owned, expectedVersion);
        if (owned.status() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        try (var writer = requireWriters().enterWriter(work.runId())) {
            manualRetry.retry(work, actor);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
        wake(work);
    }

    public void retryPublish(OwnedRun owned, Long expectedVersion, User actor) {
        var work = requireExpectedRun(owned, expectedVersion);
        publicationRetry.retry(work, actor);
        wake(work);
    }

    private void wake(RunWork work) {
        dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), work.runId()));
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
}
