package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Map;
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
        Assertions.assertEquals(RunStatus.WAITING_PUBLISH, updated.getStatus());
    }

    @Test
    void markPublishCompletedSetsDirectPushPushSucceededAndPrSkipped() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);

        PublishPipelineTxService service = newService(run, null);
        RunEntity updated = service.markPublishCompleted(run.getId());

        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, updated.getPublishStatus());
        Assertions.assertEquals(RunStatus.COMPLETED, updated.getStatus());
    }

    @Test
    void markPublishAwaitingMergeKeepsRunActiveWithSucceededPublish() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        run.setErrorCode("PUBLISH_INTERRUPTED");
        run.setErrorMessage("interrupted");
        run.setFinishedAt(Instant.now());

        PublishPipelineTxService service = newService(run, null);
        RunEntity updated = service.markPublishAwaitingMerge(run.getId());

        Assertions.assertEquals(RunStatus.AWAITING_MERGE, updated.getStatus());
        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, updated.getPublishStatus());
        Assertions.assertTrue(updated.getStatus().isActive());
        Assertions.assertFalse(updated.getStatus().isTerminal());
        Assertions.assertNull(updated.getPublishErrorStep());
        Assertions.assertNull(updated.getErrorCode());
        Assertions.assertNull(updated.getErrorMessage());
        Assertions.assertNull(updated.getFinishedAt());
    }

    @Test
    void markPublishAwaitingMergeKeepsCancelledRunUntouched() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.CANCELLED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.markPublishAwaitingMerge(run.getId());

        Assertions.assertEquals(RunStatus.CANCELLED, updated.getStatus());
        Mockito.verify(runRepository, Mockito.never()).save(ArgumentMatchers.any(RunEntity.class));
    }

    @Test
    void markPublishCompletedWithCauseWritesCauseBeforeCompletion() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.AWAITING_MERGE);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.markPublishCompleted(runId, "publish_pr_group_merged", Map.of("repositories", 2));

        Assertions.assertEquals(RunStatus.COMPLETED, updated.getStatus());
        ArgumentCaptor<AuditEventEntity> auditCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository, Mockito.times(2)).save(auditCaptor.capture());
        Assertions.assertEquals("publish_pr_group_merged", auditCaptor.getAllValues().get(0).getEventType());
        Assertions.assertEquals(AuditEvent.RUN_COMPLETED, auditCaptor.getAllValues().get(1).getEventType());
    }

    @Test
    void markPublishCompletedWithCauseStaysSilentForCancelledRun() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.CANCELLED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.markPublishCompleted(runId, "publish_pr_group_merged", Map.of("repositories", 2));

        Assertions.assertEquals(RunStatus.CANCELLED, updated.getStatus());
        Mockito.verify(auditEventRepository, Mockito.never()).save(ArgumentMatchers.any(AuditEventEntity.class));
    }

    @Test
    void resetPublishForForceMovesFailedRunToWaitingPublish() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.FAILED);
        run.setPublishStatus(RunPublishStatus.SKIPPED);
        run.setErrorCode("AGENT_EXECUTION_FAILED");
        run.setErrorMessage("agent failed");
        run.setFinishedAt(Instant.now());

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        AfterCommitHookDispatcher hookDispatcher = Mockito.mock(AfterCommitHookDispatcher.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                hookDispatcher
        );

        RunEntity updated = service.resetPublishForForce(runId, "tester");

        Assertions.assertEquals(RunStatus.WAITING_PUBLISH, updated.getStatus());
        Assertions.assertEquals(RunPublishStatus.PENDING, updated.getPublishStatus());
        Assertions.assertNull(updated.getPublishErrorStep());
        Assertions.assertNull(updated.getErrorCode());
        Assertions.assertNull(updated.getErrorMessage());
        Assertions.assertNull(updated.getFinishedAt());
        ArgumentCaptor<AuditEventEntity> auditCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository).save(auditCaptor.capture());
        Assertions.assertEquals("publish_force_requested", auditCaptor.getValue().getEventType());
        Assertions.assertEquals(ActorType.HUMAN, auditCaptor.getValue().getActorType());
        Assertions.assertTrue(auditCaptor.getValue().getPayloadJson().contains("AGENT_EXECUTION_FAILED"));
        Mockito.verify(hookDispatcher).dispatch(runId, WebhookEvent.WAITING_PUBLISH);
    }

    @Test
    void resetPublishForForceKeepsNonFailedRunUntouched() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.COMPLETED);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.resetPublishForForce(runId, "tester");

        Assertions.assertEquals(RunStatus.COMPLETED, updated.getStatus());
        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, updated.getPublishStatus());
        Mockito.verify(runRepository, Mockito.never()).save(ArgumentMatchers.any(RunEntity.class));
    }

    @Test
    void markPublishPrRejectedMovesAwaitingMergeRunToPublishFailed() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.AWAITING_MERGE);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                runRepositoryRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.markPublishPrRejected(runId, List.of("web"), 2);

        Assertions.assertEquals(RunStatus.PUBLISH_FAILED, updated.getStatus());
        Assertions.assertEquals(RunPublishStatus.FAILED, updated.getPublishStatus());
        Assertions.assertEquals("merge", updated.getPublishErrorStep());
        Assertions.assertEquals("PR_CLOSED_WITHOUT_MERGE", updated.getErrorCode());
        Assertions.assertTrue(updated.getErrorMessage().contains("web"));
        Assertions.assertNull(updated.getFinishedAt());
        ArgumentCaptor<AuditEventEntity> auditCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository, Mockito.times(2)).save(auditCaptor.capture());
        Assertions.assertEquals("publish_pr_group_rejected", auditCaptor.getAllValues().get(0).getEventType());
        Assertions.assertEquals("publish_failed", auditCaptor.getAllValues().get(1).getEventType());
    }

    @Test
    void markPublishPrRejectedMarksRejectedRepositoryPrFailed() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.AWAITING_MERGE);
        RunRepositoryEntity webRepository = RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .alias("web")
                .repoUrl("https://gitverse.com/owner/web.git")
                .prUrl("https://gitverse.com/owner/web/pulls/9")
                .prNumber(9)
                .publishStatus(RunPublishStatus.SUCCEEDED)
                .pushStatus(RunPublishStatus.SUCCEEDED)
                .prStatus(RunPublishStatus.SUCCEEDED)
                .publishCommitSha("sha")
                .createdAt(Instant.now())
                .build();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(runRepositoryRepository.findByRunIdAndAlias(runId, "web")).thenReturn(Optional.of(webRepository));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                runRepositoryRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        service.markPublishPrRejected(runId, List.of("web"), 1);

        Mockito.verify(runRepositoryRepository).updatePublishState(
                runId,
                "web",
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.FAILED,
                "sha",
                "https://gitverse.com/owner/web/pulls/9",
                9
        );
    }

    @Test
    void markPublishPrRejectedLeavesNonAwaitingMergeRunUntouched() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.COMPLETED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
        );

        RunEntity updated = service.markPublishPrRejected(runId, List.of("web"), 1);

        Assertions.assertEquals(RunStatus.COMPLETED, updated.getStatus());
        Mockito.verify(runRepository, Mockito.never()).save(ArgumentMatchers.any(RunEntity.class));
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
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        return new PublishPipelineTxService(
                runRepository,
                runScheduleRepository,
                nodeExecutionRepository,
                auditEventRepository,
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class)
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
                .build();
    }
}
