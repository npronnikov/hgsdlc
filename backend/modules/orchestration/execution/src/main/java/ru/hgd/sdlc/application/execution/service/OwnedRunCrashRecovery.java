package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.OwnedRunCrashRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class OwnedRunCrashRecovery {
    private final RunWorkerQueueRepository queue;
    private final ExecutionNodeExecutionRepository attempts;
    private final RunAccess authorization;
    private final ExternalGateBindingService adapters;
    private final RevisitWorkspaceService workspace;
    private final RunWorkflowLockService workflowLocks;
    private final OwnedRunCrashRecoveryTxService state;
    private final IdentityPort identities;
    private final RunWakeUseCase wakeup;

    /** Invoked on the assigned worker with the same writer registry used by Stop. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean recover(RunWork work, User actor, RunActivityRegistry activities) {
        boolean queued = workflowLocks.withLock(work.runId(), () -> recoverLocked(work, actor, activities));
        if (queued) {
            wakeup.wakeAfterCommit(work.runId());
        }
        return queued;
    }

    private boolean recoverLocked(RunWork work, User actor, RunActivityRegistry activities) {
        var run = authorization.requireRunOperate(work.runId(), actor);
        var owner = new Identity(work.workerId(), work.incarnationId());
        if (queue.findOwnedRun(owner, work.runId())
                .filter(row -> row.status() == RunStatus.CRASHED && row.fence().equals(work)).isEmpty()) {
            return false;
        }
        if (run.getStatus() != RunStatus.CRASHED || run.getResourceVersion() != work.resourceVersion()) {
            return false;
        }
        if (run.isDebugMode()) {
            throw new ConflictException("DEBUG_CONTINUATION_REQUIRED");
        }
        if (run.getClearedAt() != null || RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run is unavailable for crash recovery");
        }
        try (var writer = activities.enterWriter(work.runId())) {
            adapters.validateRunAdaptersAvailable(work.runId());
            var interrupted = Optional.ofNullable(work.attemptId()).flatMap(id -> attempts.findByIdAndRunId(id, work.runId()))
                    .filter(attempt -> attempt.getStatus() == NodeExecutionStatus.CRASHED
                            && Boolean.TRUE.equals(attempt.getCurrentLine()));
            var checkpoint = interrupted.filter(attempt -> NodeKind.AI.equals(attempt.getNodeKind())
                            || NodeKind.COMMAND.equals(attempt.getNodeKind()))
                    .map(attempt -> workspace.verifyCheckpoint(run, attempt.getId())).orElse(null);
            if (checkpoint == null) {
                workspace.requireWorkspace(run);
            } else {
                workspace.restoreCheckpoint(run, checkpoint);
            }
            authorization.requireRunOperate(work.runId(), actor);
            return state.queueRecoveredOwnedRun(work, checkpoint, identities.resolveActorId(actor));
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            return false;
        }
    }
}
