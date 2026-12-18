package ru.hgd.sdlc.application.externalgate.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import java.time.Instant;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DebugContinuationExternalGateCreationTest {
    @Test
    void openedGatePersistsRunEpochBeforeCallbackRegistration() {
        ExternalGateExecutionRepository gates = mock(ExternalGateExecutionRepository.class);
        when(gates.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
        RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
        var callbacks = mock(OwnedExternalGateCallbackRepository.class);
        when(callbacks.databaseNow()).thenReturn(Instant.parse("2026-01-01T00:00:00Z"));
        ExternalGateOpenTxService tx = new ExternalGateOpenTxService(gates, runs, attempts,
                mock(ExecutionRunScheduleRepository.class), queue,
                mock(AuditTxService.class), mock(AfterCommitHookDispatcher.class),
                mock(ExternalGateProperties.class), callbacks);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .status(RunStatus.RUNNING).debugContinuationEpoch(2).checkpointMode("PER_ATTEMPT").build();
        NodeExecutionEntity node = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("gate").nodeKind("external_gate").status(NodeExecutionStatus.RUNNING).currentLine(true).build();
        RunExternalGateBindingEntity binding = RunExternalGateBindingEntity.builder().id(UUID.randomUUID())
                .runId(run.getId()).nodeId("gate").adapterId("test@adapter").build();
        ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder().id(binding.getAdapterId())
                .projectId(run.getProjectId()).completionTimeoutSeconds(60)
                .completionMode(ExternalGateCompletionMode.POLLING).build();
        RunWork work = new RunWork(run.getId(), "worker", UUID.randomUUID(), 1, "gate", node.getId());
        when(runs.findById(run.getId())).thenReturn(java.util.Optional.of(run));
        when(attempts.findByIdAndRunId(node.getId(), run.getId())).thenReturn(java.util.Optional.of(node));
        when(queue.lockForTransition(work, RunStatus.RUNNING)).thenReturn(true);

        assertTrue(tx.openOwnedExternalGate(work, new ExternalGateRunPreparation.PreparedGate(binding, adapter)));

        verify(gates).save(argThat(gate -> gate.getDebugContinuationEpoch() == 2));
        assertEquals(RunStatus.WAITING_EXTERNAL_GATE, run.getStatus());
        assertEquals(NodeExecutionStatus.WAITING_EXTERNAL_GATE, node.getStatus());
    }
}
