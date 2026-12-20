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
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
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
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                Mockito.mock(RunWorkerQueueRepository.class),
                Mockito.mock(RunChangeRecorder.class)
        );

        RunEntity updated = service.markPublishAwaitingMerge(run.getId());

        Assertions.assertEquals(RunStatus.CANCELLED, updated.getStatus());
        Mockito.verify(runRepository, Mockito.never()).save(ArgumentMatchers.any(RunEntity.class));
    }

    @Test
    void completeOwnedMergeWritesCauseBeforeCompletion() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.AWAITING_MERGE);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var work = new RunWork(runId, "worker-1", UUID.randomUUID(), run.getResourceVersion(), run.getCurrentNodeId(), null);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        Mockito.when(queue.lockForTransition(work, RunStatus.AWAITING_MERGE)).thenReturn(true);
        var api = repository(runId, "api", 7);
        var web = repository(runId, "web", 9);
        var observations = List.of(view(api, true, true, "sha"), view(web, true, true, "sha"));
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(api, web));
        RunChangeRecorder changes = Mockito.mock(RunChangeRecorder.class);
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                runRepositoryRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                queue, changes
        );

        Assertions.assertTrue(service.observeOwnedMerge(work, observations));
        Mockito.verify(queue).lockForTransition(work, RunStatus.AWAITING_MERGE);
        Mockito.verify(changes).recordPullRequests(runId, observations);

        Assertions.assertEquals(RunStatus.COMPLETED, run.getStatus());
        ArgumentCaptor<AuditEventEntity> auditCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository, Mockito.times(2)).save(auditCaptor.capture());
        Assertions.assertEquals("publish_pr_group_merged", auditCaptor.getAllValues().get(0).getEventType());
        Assertions.assertEquals(AuditEvent.RUN_COMPLETED, auditCaptor.getAllValues().get(1).getEventType());
    }

    @Test
    void completeOwnedMergeStaysSilentForCancelledRun() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.CANCELLED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        var work = new RunWork(runId, "worker-1", UUID.randomUUID(), run.getResourceVersion(), run.getCurrentNodeId(), null);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        Mockito.when(queue.lockForTransition(work, RunStatus.AWAITING_MERGE)).thenReturn(false);
        RunChangeRecorder changes = Mockito.mock(RunChangeRecorder.class);
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                queue, changes
        );

        Assertions.assertFalse(service.observeOwnedMerge(work, List.of(view(repository(runId, "api", 7), true, true, "sha"))));
        Mockito.verify(queue).lockForTransition(work, RunStatus.AWAITING_MERGE);
        Mockito.verifyNoInteractions(changes);

        Assertions.assertEquals(RunStatus.CANCELLED, run.getStatus());
        Mockito.verify(auditEventRepository, Mockito.never()).save(ArgumentMatchers.any(AuditEventEntity.class));
    }

    @Test
    void rejectOwnedMergeMovesAwaitingMergeRunToPublishFailed() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.AWAITING_MERGE);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var work = new RunWork(runId, "worker-1", UUID.randomUUID(), run.getResourceVersion(), run.getCurrentNodeId(), null);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        Mockito.when(queue.lockForTransition(work, RunStatus.AWAITING_MERGE)).thenReturn(true);
        var api = repository(runId, "api", 7);
        var web = repository(runId, "web", 9);
        var observations = List.of(view(api, true, true, "sha"), view(web, false, true, null));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(api, web));
        RunChangeRecorder changes = Mockito.mock(RunChangeRecorder.class);
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                runRepositoryRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                queue, changes
        );

        Assertions.assertTrue(service.observeOwnedMerge(work, observations));
        Mockito.verify(queue).lockForTransition(work, RunStatus.AWAITING_MERGE);
        Mockito.verify(changes).recordPullRequests(runId, observations);

        Assertions.assertEquals(RunStatus.PUBLISH_FAILED, run.getStatus());
        Assertions.assertEquals(RunPublishStatus.FAILED, run.getPublishStatus());
        Assertions.assertEquals("merge", run.getPublishErrorStep());
        Assertions.assertEquals("PR_CLOSED_WITHOUT_MERGE", run.getErrorCode());
        Assertions.assertTrue(run.getErrorMessage().contains("web"));
        Assertions.assertNull(run.getFinishedAt());
        ArgumentCaptor<AuditEventEntity> auditCaptor = ArgumentCaptor.forClass(AuditEventEntity.class);
        Mockito.verify(auditEventRepository, Mockito.times(2)).save(auditCaptor.capture());
        Assertions.assertEquals("publish_pr_group_rejected", auditCaptor.getAllValues().get(0).getEventType());
        Assertions.assertEquals("publish_failed", auditCaptor.getAllValues().get(1).getEventType());
    }

    @Test
    void rejectOwnedMergeMarksRejectedRepositoryPrFailed() {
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
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepository.save(ArgumentMatchers.any(RunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(auditEventRepository.save(ArgumentMatchers.any(AuditEventEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(runRepositoryRepository.findByRunIdAndAlias(runId, "web")).thenReturn(Optional.of(webRepository));
        var work = new RunWork(runId, "worker-1", UUID.randomUUID(), run.getResourceVersion(), run.getCurrentNodeId(), null);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        Mockito.when(queue.lockForTransition(work, RunStatus.AWAITING_MERGE)).thenReturn(true);
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(webRepository));
        var observations = List.of(view(webRepository, false, true, null));
        RunChangeRecorder changes = Mockito.mock(RunChangeRecorder.class);
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                auditEventRepository,
                runRepositoryRepository,
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                queue, changes
        );

        Assertions.assertTrue(service.observeOwnedMerge(work, observations));
        Mockito.verify(queue).lockForTransition(work, RunStatus.AWAITING_MERGE);
        Mockito.verify(changes).recordPullRequests(runId, observations);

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
    void rejectOwnedMergeLeavesNonAwaitingMergeRunUntouched() {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        run.setStatus(RunStatus.COMPLETED);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));
        var work = new RunWork(runId, "worker-1", UUID.randomUUID(), run.getResourceVersion(), run.getCurrentNodeId(), null);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        Mockito.when(queue.lockForTransition(work, RunStatus.AWAITING_MERGE)).thenReturn(false);
        RunChangeRecorder changes = Mockito.mock(RunChangeRecorder.class);
        PublishPipelineTxService service = new PublishPipelineTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(AfterCommitHookDispatcher.class),
                queue, changes
        );

        Assertions.assertFalse(service.observeOwnedMerge(work, List.of(view(repository(runId, "web", 9), false, true, null))));
        Mockito.verify(queue).lockForTransition(work, RunStatus.AWAITING_MERGE);
        Mockito.verifyNoInteractions(changes);

        Assertions.assertEquals(RunStatus.COMPLETED, run.getStatus());
        Mockito.verify(runRepository, Mockito.never()).save(ArgumentMatchers.any(RunEntity.class));
    }

    private PublishPipelineTxService newService(RunEntity run, NodeExecutionEntity nodeExecution) {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionRunScheduleRepository runScheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);

        Mockito.when(runRepository.findByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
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
                Mockito.mock(AfterCommitHookDispatcher.class),
                Mockito.mock(RunWorkerQueueRepository.class),
                Mockito.mock(RunChangeRecorder.class)
        );
    }

    private RunRepositoryEntity repository(UUID runId, String alias, int prNumber) {
        return RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(runId).alias(alias)
                .prUrl("https://gitverse.com/owner/" + alias + "/pulls/" + prNumber).prNumber(prNumber)
                .prStatus(RunPublishStatus.SUCCEEDED).build();
    }

    private RunPrStateView view(RunRepositoryEntity repository, boolean merged, boolean closed, String sha) {
        return new RunPrStateView(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber(), merged, closed, sha, false);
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
