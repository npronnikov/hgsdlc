package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.support.RunOperationWithoutEffect;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Set;
import java.util.UUID;

public class RoutedRunContinuation implements RunContinuationUseCase {
    private static final Set<RunStatus> CONTINUED = Set.of(RunStatus.QUEUED, RunStatus.RUNNING);
    private final AuthorizationService authorizationService;
    private final RunOwnerLifecycle owner;
    private final ActivityRequestContextPort requestContext;

    public RoutedRunContinuation(AuthorizationService authorizationService, RunOwnerLifecycle owner,
            ActivityRequestContextPort requestContext) {
        this.authorizationService = authorizationService;
        this.owner = owner;
        this.requestContext = requestContext;
    }

    @Override
    public RunEntity resumeRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        // отметка войдёт в журнал, только если ответ успешен: неудачу запроса перехватчик записывает и так
        if (RunOperationWithoutEffect.resumeChangesNothing(before.getStatus())) {
            RunOperationWithoutEffect.mark(requestContext, before.getStatus());
        }
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.resume(runId, before.getResourceVersion(), user, authorization));
    }

    @Override
    public RunEntity recoverCrashedRun(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (before.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Recovery is allowed only for crashed runs");
        }
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.recover(runId, before.getResourceVersion(), user, authorization));
    }

    @Override
    public RunEntity retryRunAndDispatch(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (before.getStatus() != RunStatus.FAILED) {
            throw new ConflictException("Retry is allowed only for failed runs");
        }
        return observeOwnerTransition(before, user, CONTINUED,
                () -> owner.retry(runId, before.getResourceVersion(), user, authorization));
    }

    @Override
    public RunEntity retryPublish(UUID runId, User user, String authorization) {
        var before = authorizationService.requireRunOperate(runId, user);
        if (before.getStatus() == RunStatus.COMPLETED) {
            RunOperationWithoutEffect.mark(requestContext, before.getStatus());
            return before;
        }
        return observeOwnerTransition(before, user,
                Set.of(RunStatus.WAITING_PUBLISH, RunStatus.AWAITING_MERGE, RunStatus.COMPLETED),
                () -> owner.retryPublish(runId, before.getResourceVersion(), user, authorization));
    }

    private RunEntity observeOwnerTransition(RunEntity before, User user, Set<RunStatus> acceptedStatuses, Runnable send) {
        UUID runId = before.getId();
        try {
            send.run();
        } catch (RunWorkerUnavailableException unknown) {
            var current = authorizationService.requireRunOperate(runId, user);
            if (current.getResourceVersion() > before.getResourceVersion()
                    && current.getStatus() != before.getStatus() && acceptedStatuses.contains(current.getStatus())) {
                return current;
            }
            throw unknown;
        }
        return authorizationService.requireRunOperate(runId, user);
    }
}
