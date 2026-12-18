package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunManualRetryTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedRunManualRetry {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunManualRetry.class);

    private final AuthorizationService authorization;
    private final RunWorkflowLockService workflowLocks;
    private final ExecutionRunRepository runs;
    private final RunManualRetryPreparation preparation;
    private final RunManualRetryTxService retryState;
    private final RunRecoveryTxService recovery;
    private final IdentityPort identities;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retry(RunWork work, User user) {
        authorization.requireRunOperate(work.runId(), user);
        return workflowLocks.withLock(work.runId(), () -> retryLocked(work, user));
    }

    private RunEntity retryLocked(RunWork work, User user) {
        var run = getRun(work.runId());
        var failed = preparation.requireRetryableExecution(run);
        String actorId = identities.resolveActorId(user);
        var reservation = retryState.reserveOwnedManualRetry(work);
        try {
            preparation.restoreWorkspace(run, failed);
            retryState.queueOwnedManualRetry(reservation, failed.getNodeId(), actorId, failed.getAttemptNo(),
                    failed.getErrorCode(), failed.getId());
        } catch (RuntimeException failure) {
            try {
                recovery.releaseOwnedRetryReservation(reservation);
            } catch (RuntimeException releaseFailure) {
                log.warn("retry reservation cleanup failed for run_id={}", work.runId(), releaseFailure);
            }
            throw failure;
        }
        return getRun(work.runId());
    }

    private RunEntity getRun(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
