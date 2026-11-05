package ru.hgd.sdlc.application.externalgate.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class DebugContinuationExternalCallbackTest {
    @Test
    void oldExternalGateCallbackCannotClaimAfterItsLineWasExcluded() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExternalGateExecutionRepository external = mock(ExternalGateExecutionRepository.class);
        ExternalGateTxService tx = mock(ExternalGateTxService.class);
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodes = mock(ExecutionNodeExecutionRepository.class);
        when(external.findById(executionId)).thenReturn(Optional.of(ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId).nodeExecutionId(nodeExecutionId).build()));
        when(runs.findById(runId)).thenReturn(Optional.of(RunEntity.builder().id(runId)
                .checkpointMode("PER_ATTEMPT").debugContinuationEpoch(1).build()));
        when(nodes.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(
                NodeExecutionEntity.builder().id(nodeExecutionId).runId(runId).currentLine(false).build()));
        ExternalGateResolutionService service = new ExternalGateResolutionService(external, null, null, tx,
                runs, nodes, null, null, null, null, null, null, null, null, null, null, null);
        service.setEpochCoordination(new DebugWorkerEpochService(runs), new RunWorkflowLockService());

        service.resolveTerminal(executionId, null, "callback", null);

        verify(tx, never()).claimForResolving(executionId);
    }

    @Test
    void callbackAndRecoveryForEarlierRetainedGateKeepCreationEpoch() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExternalGateExecutionRepository external = mock(ExternalGateExecutionRepository.class);
        ExternalGateTxService tx = mock(ExternalGateTxService.class);
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodes = mock(ExecutionNodeExecutionRepository.class);
        when(external.findById(executionId)).thenReturn(Optional.of(ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId).nodeExecutionId(nodeExecutionId)
                .debugContinuationEpoch(0).build()));
        when(runs.findById(runId)).thenReturn(Optional.of(RunEntity.builder().id(runId)
                .checkpointMode("PER_ATTEMPT").debugContinuationEpoch(1).build()));
        when(nodes.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(
                NodeExecutionEntity.builder().id(nodeExecutionId).runId(runId).currentLine(true).build()));
        ExternalGateResolutionService service = new ExternalGateResolutionService(external, null, null, tx,
                runs, nodes, null, null, null, null, null, null, null, null, null, null, null);
        service.setEpochCoordination(new DebugWorkerEpochService(runs), new RunWorkflowLockService());

        assertDoesNotThrow(() -> service.resolveTerminal(executionId, null, "callback", null));
        assertDoesNotThrow(() -> service.recoverOrphanedTerminal(executionId));

        verifyNoInteractions(tx);
    }
}
