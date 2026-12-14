package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Locale;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class OwnedRunCrashRecoveryTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final RunCreationGuard creationGuard;
    private final RunExternalGateBindingRepository externalGateBindingRepository;
    private final RunNodeTransitionTxService nodeTransitions;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean queueRecoveredOwnedRun(RunWork work, RevisitCheckpoint checkpoint,
            String actorId) {
        var run = runRepository.findById(work.runId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + work.runId()));
        if (run.getStatus() != RunStatus.CRASHED || run.getResourceVersion() != work.resourceVersion()) {
            return false;
        }
        creationGuard.check(run.getProjectId(), run.getTargetBranch(), run.isDebugMode(), run.getLaunchSource());
        if (!workerQueue.lockForTransition(work, RunStatus.CRASHED)) {
            return false;
        }
        if (run.getClearedAt() != null || run.isDebugMode() || RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run is unavailable for crash recovery");
        }
        var interrupted = Optional.ofNullable(work.attemptId())
                .flatMap(id -> nodeExecutionRepository.findByIdAndRunId(id, work.runId()))
                .filter(row -> row.getStatus() == NodeExecutionStatus.CRASHED
                        && Boolean.TRUE.equals(row.getCurrentLine()));
        if (checkpoint != null) {
            var attempt = interrupted.orElseThrow(() -> new ConflictException("Interrupted attempt changed during recovery"));
            if (!nodeTransitions.matchesCheckpoint(work, attempt, checkpoint)) {
                throw new ConflictException("Attempt checkpoint changed during recovery");
            }
        } else if (interrupted.filter(row -> NodeKind.AI.equals(row.getNodeKind())
                || NodeKind.COMMAND.equals(row.getNodeKind())).isPresent()) {
            throw new ConflictException("Interrupted attempt checkpoint is required");
        }
        interrupted.ifPresent(attempt -> {
            attempt.setCurrentLine(false);
            nodeExecutionRepository.save(attempt);
        });

        externalGateBindingRepository.assertRunAdaptersAvailable(run.getId());
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedAt(clockPort.now());
        run.setQueuedReason(null);
        run.setFinishedAt(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(schedules, run, clockPort);
        nodeTransitions.appendAuditInternal(
                run.getId(),
                interrupted.map(NodeExecutionEntity::getId).orElse(null),
                null,
                AuditEvent.RUN_CRASH_RECOVERY_REQUESTED,
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf(
                        "previous_status", RunStatus.CRASHED.name().toLowerCase(Locale.ROOT),
                        "resumed_node_id", run.getCurrentNodeId()
                )
        );
        return true;
    }
}
