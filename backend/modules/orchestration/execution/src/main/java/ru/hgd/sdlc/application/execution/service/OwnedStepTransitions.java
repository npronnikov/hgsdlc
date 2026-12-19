package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.countConsecutiveRetryableFailures;
import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.isRetryable;
import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.resolveAiRetryPolicy;
import static ru.hgd.sdlc.application.execution.support.RunFlowSnapshot.normalizeNodeKind;

/** Common fenced finalization operations under the owner's per-Run writer registration. */
@Service
@RequiredArgsConstructor
public class OwnedStepTransitions {
    private final RunWorkerQueueRepository workerQueue;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<RunActivityRegistry> ownedActivities;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunNodeTransitionTxService nodeTransitions;
    private final RevisitWorkspaceService revisitWorkspace;

    @Transactional(propagation = Propagation.NEVER)
    public StepResult completeOwnedNode(RunWork work, String handler, String summary) {
        return StepResult.confirmed(nodeTransitions.completeOwnedNode(work, handler, summary), StepResult.ROUTED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public StepResult completeOwnedRevisit(RunWork work, RunEntity run, RevisitDecision decision, String summary) {
        acpProcessLifecyclePort.stop(run.getId(), "prepare owned AI revisit");
        if (!isCurrentOwnedRun(work)) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var target = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(objectMapper, run), decision.targetNodeId());
        String targetKind = normalizeNodeKind(target);
        if (!NodeKind.AI.equals(targetKind) && !NodeKind.COMMAND.equals(targetKind)) {
            throw new ValidationException("revisit target must be ai or command: " + decision.targetNodeId());
        }
        var prepared = revisitWorkspace.prepareOwnedRevisit(run, work.attemptId(), decision.targetNodeId(),
                decision.keepChanges());
        return StepResult.confirmed(nodeTransitions.completeOwnedRevisit(work, decision, targetKind, prepared, summary),
                StepResult.REVISITED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public StepResult finishOwnedFailure(RunWork work, NodeFailureException failure) {
        if (work.attemptId() == null || isOwnedAdmissionClosed() || !isCurrentOwnedRun(work)) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var run = runRepository.findById(work.runId())
                .orElseThrow(() -> new ValidationException("Run not found: " + work.runId()));
        var node = RunFlowSnapshot.requireCurrentNode(RunFlowSnapshot.parse(objectMapper, run), work.nodeId());
        var retry = resolveAiRetryPolicy(node);
        if (!isRetryable(retry, failure.getErrorCode())) {
            return StepResult.confirmed(nodeTransitions.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails()), StepResult.FAILURE_RECORDED);
        }
        int usedRetries = countConsecutiveRetryableFailures(
                nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), node.getId()), retry.onErrors(), work.attemptId());
        if (usedRetries >= retry.attempts()) {
            return StepResult.confirmed(nodeTransitions.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails(),
                    new RunNodeTransitionTxService.RetryLimit(retry.attempts(), usedRetries)), StepResult.FAILURE_RECORDED);
        }

        RevisitCheckpoint checkpoint;
        try {
            acpProcessLifecyclePort.stop(run.getId(), "restore checkpoint before AI retry");
            if (!isCurrentOwnedRun(work)) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            checkpoint = revisitWorkspace.restoreOwnedRetry(run, work.attemptId());
        } catch (RuntimeException restoreFailure) {
            if (isOwnedAdmissionClosed()) {
                return StepResult.NO_CONFIRMED_ADVANCE;
            }
            String errorCode = restoreFailure instanceof AcpRuntimeException acpFailure
                    && "ACP_COMPLETION_STOP_UNCONFIRMED".equals(acpFailure.getErrorCode())
                    ? acpFailure.getErrorCode() : "RETRY_PATH_FAILED";
            String message = restoreFailure.getMessage() == null ? "Could not restore the attempt checkpoint"
                    : restoreFailure.getMessage();
            return StepResult.confirmed(nodeTransitions.recordOwnedNodeFailure(work, errorCode, message,
                    failure.getAuditEventType(), failure.getDetails()), StepResult.FAILURE_RECORDED);
        }
        return StepResult.confirmed(!isOwnedAdmissionClosed()
                && nodeTransitions.queueOwnedRetry(work, checkpoint, failure.getErrorCode(), failure.getMessage(),
                        failure.getAuditEventType(), failure.getDetails(),
                        new RunNodeTransitionTxService.RetryLimit(retry.attempts(), usedRetries)), StepResult.RETRY_QUEUED);
    }

    public boolean isCurrentOwnedRun(RunWork work) {
        return isOwnedWorkAt(work, RunStatus.RUNNING);
    }

    public boolean isOwnedWorkAt(RunWork work, RunStatus status) {
        return workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == status && work.equals(row.fence())).isPresent();
    }

    public boolean isOwnedAdmissionClosed() {
        var activities = ownedActivities.getIfAvailable();
        return activities != null && activities.isAdmissionClosed();
    }
}
