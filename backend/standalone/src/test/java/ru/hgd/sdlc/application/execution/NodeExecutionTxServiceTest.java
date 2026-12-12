package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class NodeExecutionTxServiceTest {

    @Test
    void markNodeExecutionCancelledStoresCapacityRequeueReasonOnExecution() {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        NodeExecutionTxService service = new NodeExecutionTxService(
                runRepository,
                nodeExecutionRepository,
                auditEventRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.class),
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository.class)
        );
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("ai-step")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(
                RunEntity.builder().id(runId).status(RunStatus.RUNNING).build()));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(executionId, runId))
                .thenReturn(Optional.of(execution));
        Mockito.when(auditEventRepository.save(Mockito.any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.markNodeExecutionCancelled(runId, executionId, "capacity_requeue");

        Assertions.assertEquals(NodeExecutionStatus.CANCELLED, execution.getStatus());
        Assertions.assertEquals("capacity_requeue", execution.getErrorCode());
        Assertions.assertEquals("capacity_requeue", execution.getErrorMessage());
        Mockito.verify(nodeExecutionRepository).save(execution);
        ArgumentCaptor<AuditEventEntity> eventCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository).save(eventCaptor.capture());
        Assertions.assertTrue(eventCaptor.getValue().getPayloadJson().contains("\"reason\":\"capacity_requeue\""));
    }
}
