package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RunManualRetryTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionRunScheduleRepository schedules;
    private final RunWorkerQueueRepository workerQueue;
    private final RunExternalGateBindingRepository externalGateBindingRepository;
    private final RunNodeTransitionTxService nodeTransitions;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserveRunForManualAiRetry(UUID runId) {
        reserveManualRetry(getRun(runId));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunWork reserveOwnedManualRetry(RunWork work) {
        if (!workerQueue.lockForTransition(work, RunStatus.FAILED)) {
            throw new ConflictException("Run changed before manual retry");
        }
        var run = getRun(work.runId());
        reserveManualRetry(run);
        runRepository.flush();
        return new RunWork(work.runId(), work.workerId(), work.incarnationId(), run.getResourceVersion(),
                work.nodeId(), work.attemptId());
    }

    private void reserveManualRetry(RunEntity run) {
        if (run.getStatus() != RunStatus.FAILED || run.getExternalGateRetryReservedAt() != null) {
            throw new ConflictException("Run is unavailable for retry");
        }
        externalGateBindingRepository.assertRunAdaptersAvailable(run.getId());
        run.setExternalGateRetryReservedAt(clockPort.now());
        runRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetRunForManualAiRetry(
            UUID runId,
            String nodeId,
            String actorId,
            int previousAttemptNo,
            String errorCode,
            UUID failedExecutionId
    ) {
        return resetRunForManualRetry(getRun(runId), nodeId, actorId, previousAttemptNo, errorCode, failedExecutionId,
                RunStatus.RUNNING);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity queueOwnedManualRetry(RunWork reserved, String nodeId, String actorId, int previousAttemptNo,
            String errorCode, UUID failedExecutionId) {
        if (!workerQueue.lockForTransition(reserved, RunStatus.FAILED)) {
            throw new ConflictException("Run changed during manual retry");
        }
        var run = getRun(reserved.runId());
        if (run.getExternalGateRetryReservedAt() == null) {
            throw new ConflictException("The manual retry reservation no longer exists");
        }
        run.setQueuedAt(clockPort.now());
        run.setQueuedReason("manual_retry");
        return resetRunForManualRetry(run, nodeId, actorId, previousAttemptNo, errorCode, failedExecutionId, RunStatus.QUEUED);
    }

    private RunEntity resetRunForManualRetry(RunEntity run, String nodeId, String actorId, int previousAttemptNo,
            String errorCode, UUID failedExecutionId, RunStatus status) {
        UUID runId = run.getId();
        externalGateBindingRepository.assertRunAdaptersAvailable(runId);
        if (run.usesPerAttemptCheckpoints()) {
            if (failedExecutionId == null) {
                throw new ConflictException("Failed execution is required for per-attempt retry");
            }
            NodeExecutionEntity failed = nodeExecutionRepository.findByIdAndRunId(failedExecutionId, runId)
                    .orElseThrow(() -> new NotFoundException("Node execution not found: " + failedExecutionId));
            if (failed.getStatus() != NodeExecutionStatus.FAILED
                    || !Boolean.TRUE.equals(failed.getCurrentLine())
                    || !Objects.equals(failed.getNodeId(), nodeId)
                    || failed.getAttemptNo() != previousAttemptNo
                    || !Objects.equals(failed.getErrorCode(), errorCode)) {
                throw new ConflictException("Failed execution changed during manual retry");
            }
            failed.setCurrentLine(false);
            nodeExecutionRepository.save(failed);
        }
        run.setStatus(status);
        run.setCurrentNodeId(nodeId);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        run.setExternalGateRetryReservedAt(null);
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(schedules, run, clockPort);
        nodeTransitions.appendAuditInternal(
                runId,
                null,
                null,
                "run_retry_requested",
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf(
                        "reason", errorCode == null ? null : errorCode.toLowerCase(),
                        "node_id", nodeId,
                        "previous_attempt_no", previousAttemptNo,
                        "rollback_to_pre_attempt", true
                )
        );
        return run;
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
