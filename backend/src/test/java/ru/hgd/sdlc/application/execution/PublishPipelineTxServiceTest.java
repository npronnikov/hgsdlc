package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class PublishPipelineTxServiceTest {

    @Test
    void markRunWaitingPublishSetsDirectPushStatuses() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        NodeExecutionEntity nodeExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("terminal_node")
                .nodeKind("terminal")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        PublishPipelineTxService service = newService(run, nodeExecution);
        RunEntity updated = service.markRunWaitingPublish(run.getId(), executionId, "terminal_node");

        Assertions.assertEquals(RunPublishStatus.PENDING, updated.getPublishStatus());
        Assertions.assertEquals(RunPublishStatus.PENDING, updated.getPushStatus());
        Assertions.assertEquals(RunPublishStatus.SKIPPED, updated.getPrStatus());
    }

    @Test
    void markPublishCompletedSetsDirectPushPushSucceededAndPrSkipped() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);

        PublishPipelineTxService service = newService(run, null);
        RunEntity updated = service.markPublishCompleted(run.getId());

        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, updated.getPushStatus());
        Assertions.assertEquals(RunPublishStatus.SKIPPED, updated.getPrStatus());
    }

    private PublishPipelineTxService newService(RunEntity run, NodeExecutionEntity nodeExecution) {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionRunScheduleRepository runScheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);

        Mockito.when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        if (nodeExecution != null) {
            Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecution.getId(), run.getId()))
                    .thenReturn(Optional.of(nodeExecution));
        }
        Mockito.when(nodeExecutionRepository.save(ArgumentMatchers.any(NodeExecutionEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.findFirstByRunIdOrderBySequenceNoDesc(run.getId()))
                .thenReturn(Optional.empty());
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        return new PublishPipelineTxService(
                runRepository,
                runScheduleRepository,
                nodeExecutionRepository,
                auditEventRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(HookDispatchService.class)
        );
    }

    private RunEntity baseRun(UUID runId, RunPublishMode publishMode) {
        return RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@1.0")
                .flowSnapshotJson("{\"nodes\":[]}")
                .publishMode(publishMode)
                .workBranch("codex/test")
                .status(RunStatus.RUNNING)
                .currentNodeId("terminal_node")
                .featureRequest("feature")
                .createdBy("tester")
                .createdAt(Instant.now())
                .publishStatus(RunPublishStatus.PENDING)
                .pushStatus(RunPublishStatus.PENDING)
                .prStatus(RunPublishStatus.PENDING)
                .build();
    }
}
