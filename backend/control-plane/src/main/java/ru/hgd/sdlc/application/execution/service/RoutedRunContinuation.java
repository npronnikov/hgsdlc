package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Set;
import java.util.UUID;

public class RoutedRunContinuation implements RunContinuationUseCase {
    private static final Set<RunStatus> CONTINUED = Set.of(RunStatus.QUEUED, RunStatus.RUNNING);
    private final AuthorizationViews authorizationService;
    private final RunOwnerLifecycle owner;

    public RoutedRunContinuation(AuthorizationViews authorizationService, RunOwnerLifecycle owner) {
        this.authorizationService = authorizationService;
        this.owner = owner;
    }

    @Override
    public RunView resumeRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperateSnapshot(runId, user);
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.resume(runId, before.resourceVersion(), user, authorization));
    }

    @Override
    public RunView recoverCrashedRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperateSnapshot(runId, user);
        if (before.status() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.recover(runId, before.resourceVersion(), user, authorization));
    }

    @Override
    public RunView retryRunAndDispatch(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperateSnapshot(runId, user);
        if (before.status() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.retry(runId, before.resourceVersion(), user, authorization));
    }

    @Override
    public RunView retryPublish(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperateSnapshot(runId, user);
        if (before.status() == RunStatus.COMPLETED) {
            return before;
        }
        return observeOwnerTransition(before, user,
                Set.of(RunStatus.WAITING_PUBLISH, RunStatus.AWAITING_MERGE, RunStatus.COMPLETED),
                () -> owner.retryPublish(runId, before.resourceVersion(), user, authorization));
    }

    private RunView observeOwnerTransition(RunView before, User user, Set<RunStatus> acceptedStatuses, Runnable send) {
        UUID runId = before.id();
        try {
            send.run();
        } catch (RunWorkerUnavailableException unknown) {
            var current = authorizationService.requireRunOperateSnapshot(runId, user);
            if (current.resourceVersion() > before.resourceVersion()
                    && current.status() != before.status() && acceptedStatuses.contains(current.status())) {
                return current;
            }
            throw unknown;
        }
        return authorizationService.requireRunOperateSnapshot(runId, user);
    }
}
