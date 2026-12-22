package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Mockito.*;

class AiPreparationRecoveryTest {
    @Test
    void restartAfterMissingInputWasRecordedBeforeFailureTransitionReconcilesTheExactAttempt() {
        var runs = mock(ExecutionRunRepository.class);
        var attempts = mock(ExecutionNodeExecutionRepository.class);
        var events = mock(ExecutionAuditEventRepository.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var json = new JsonPayloads(new ObjectMapper());
        var starts = new NodeExecutionTxService(runs, attempts, events, json, queue, null);
        var recovery = new RunRecoveryTxService(runs, null, attempts, null, null, queue, null, null,
                mock(AuditTxService.class), Instant::now, json, mock(NotificationDispatch.class));
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED)
                .currentNodeId("draft").checkpointMode("PER_ATTEMPT").build();
        var queued = new RunWork(run.getId(), "worker", UUID.randomUUID(), 1, "draft", null);
        var checkpoint = new PreparedCheckpoint("sha", "refs/checkpoint/test", Instant.now(), "checkpoint_created", List.of());
        var plan = new NodeExecutionTxService.AttemptPlan(UUID.randomUUID(), "ai", 1, checkpoint);
        when(queue.lockForTransition(queued, RunStatus.QUEUED)).thenReturn(true);
        when(runs.findByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(events.save(any(AuditEventEntity.class))).thenAnswer(returnsFirstArg());
        when(attempts.save(any(NodeExecutionEntity.class))).thenAnswer(returnsFirstArg());

        assertTrue(starts.recordAiPreparationFailureStart(queued, plan));
        var saved = ArgumentCaptor.forClass(NodeExecutionEntity.class);
        verify(attempts).save(saved.capture());
        var interrupted = saved.getValue();
        assertNull(interrupted.getAgentSessionId());
        assertEquals(RunStatus.RUNNING, run.getStatus());
        assertEquals(NodeExecutionStatus.RUNNING, interrupted.getStatus());
        assertTrue(interrupted.getCurrentLine());

        // The previous incarnation no longer owns this start. Only the replacement can reconcile it.
        var stale = new RunWork(run.getId(), "worker", queued.incarnationId(), 2, "draft", plan.attemptId());
        var restarted = new RunWork(run.getId(), "worker", UUID.randomUUID(), 2, "draft", plan.attemptId());
        when(queue.lockForTransition(restarted, RunStatus.RUNNING)).thenReturn(true);
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(attempts.findByIdAndRunId(plan.attemptId(), run.getId())).thenReturn(Optional.of(interrupted));
        assertFalse(recovery.reconcileInterruptedOwnedExecution(stale, RunStatus.RUNNING));
        assertEquals(RunStatus.RUNNING, run.getStatus());
        assertTrue(recovery.reconcileInterruptedOwnedExecution(restarted, RunStatus.RUNNING));
        assertEquals(RunStatus.CRASHED, run.getStatus());
        assertEquals(NodeExecutionStatus.CRASHED, interrupted.getStatus());
        assertEquals(checkpoint.ref(), interrupted.getCheckpointRef());
        assertEquals(checkpoint.sha(), interrupted.getPreAttemptSha());
        assertTrue(RunContinuationPolicy.canRecover(RuntimeViewMapper.run(run), RuntimeViewMapper.node(interrupted)));
    }
}
