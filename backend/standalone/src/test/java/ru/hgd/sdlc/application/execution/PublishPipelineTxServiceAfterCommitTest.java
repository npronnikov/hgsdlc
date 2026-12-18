package ru.hgd.sdlc.application.execution;

import static ru.hgd.sdlc.runtime.support.NotificationTestDeliveries.*;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class PublishPipelineTxServiceAfterCommitTest extends RuntimeIntegrationTestBase {
    @Autowired
    private PublishPipelineTxService publishPipelineTxService;

    @Autowired
    private WorkerRegistrationSession worker;

    @Autowired
    private RunWorkerQueueRepository queue;

    @MockBean
    private HookDispatchService hookDispatchService;

    @SpyBean
    private AfterCommitHookDispatcher afterCommitHookDispatcher;

    private UUID runId;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        reset(hookDispatchService, afterCommitHookDispatcher);
        stubEnqueue(hookDispatchService);
        UUID projectId = createProject("file:///unused.git").getId();
        runId = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("publish-after-commit@1.0")
                .flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.WAITING_PUBLISH)
                .currentNodeId("publish")
                .featureRequest("Publish safely")
                .publishMode(RunPublishMode.DIRECT_PUSH)
                .publishStatus(RunPublishStatus.RUNNING)
                .workBranch("codex/publish-after-commit")
                .createdBy("test")
                .createdAt(Instant.parse("2026-08-29T10:15:30Z"))
                .build());
    }

    @Test
    void retryFailedPublishDispatchesWaitingHookOnceAfterCommit() {
        publishStep(tx -> tx.markPublishFailed(runId, "push", "PUSH_FAILED", "Try again"));
        List<String> observed = new ArrayList<>();
        doAnswer(invocation -> {
            observed.add(jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.WAITING_PUBLISH));

        publishPipelineTxService.resetOwnedPublishForRetry(work(), "reviewer");
        publishPipelineTxService.resetOwnedPublishForRetry(work(), "reviewer");

        assertEquals(List.of("WAITING_PUBLISH"), observed);
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.WAITING_PUBLISH));
    }

    @Test
    void publishCompletedWebhookIsDroppedWhenTransactionRollsBackAfterRegistration() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new RuntimeException("simulated late publish failure");
        }).when(afterCommitHookDispatcher).dispatch(runId, WebhookEvent.PUBLISH_COMPLETED);

        assertThrows(RuntimeException.class, () -> publishStep(tx -> tx.markPublishCompleted(runId)));

        assertEquals(RunStatus.WAITING_PUBLISH, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
        verify(hookDispatchService, never()).deliver(org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void auditDerivedWebhookIsDroppedWhenTransactionRollsBackAfterRegistration() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new RuntimeException("simulated late audit failure");
        }).when(afterCommitHookDispatcher).dispatch(runId, WebhookEvent.RUN_COMPLETED);

        assertThrows(RuntimeException.class, () -> publishStep(tx -> tx.markPublishCompleted(runId)));

        assertEquals(RunStatus.WAITING_PUBLISH, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
        verify(hookDispatchService, never()).deliver(org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void completedPublishHooksObserveCommittedStateOnceAndInRegistrationOrder() {
        List<WebhookEvent> observedOrder = new ArrayList<>();
        List<String> observedStatuses = new ArrayList<>();
        List<Long> observedAuditCounts = new ArrayList<>();
        doAnswer(invocation -> {
            observedOrder.add(event(invocation.getArgument(0)));
            observedStatuses.add(jdbcTemplate.queryForObject(
                    "SELECT status FROM runs WHERE id = ?",
                    String.class,
                    runId
            ));
            observedAuditCounts.add(auditEventRepository.countByRunId(runId));
            return null;
        }).when(hookDispatchService).deliver(org.mockito.ArgumentMatchers.argThat(ids -> ids.getFirst().equals(runId)));

        publishStep(tx -> tx.markPublishCompleted(runId));

        assertEquals(List.of(WebhookEvent.PUBLISH_COMPLETED, WebhookEvent.RUN_COMPLETED), observedOrder);
        assertEquals(List.of("COMPLETED", "COMPLETED"), observedStatuses);
        assertEquals(List.of(1L, 1L), observedAuditCounts);
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.PUBLISH_COMPLETED));
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.RUN_COMPLETED));
    }

    @Test
    void failedPublishHookDoesNotRollBackStateOrPreventLaterAuditHook() {
        AtomicReference<String> statusObservedByLaterHook = new AtomicReference<>();
        doThrow(new RuntimeException("simulated publish hook failure"))
                .when(hookDispatchService).deliver(ids(runId, WebhookEvent.PUBLISH_COMPLETED));
        doAnswer(invocation -> {
            statusObservedByLaterHook.set(jdbcTemplate.queryForObject(
                    "SELECT status FROM runs WHERE id = ?",
                    String.class,
                    runId
            ));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.RUN_COMPLETED));

        assertDoesNotThrow(() -> publishStep(tx -> tx.markPublishCompleted(runId)));

        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(1L, auditEventRepository.countByRunId(runId));
        assertEquals("COMPLETED", statusObservedByLaterHook.get());
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.PUBLISH_COMPLETED));
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.RUN_COMPLETED));
    }
    private RunWork work() {
        return queue.findOwnedRun(worker.identity(), runId).orElseThrow().fence();
    }

    private void publishStep(Consumer<PublishPipelineTxService> update) {
        publishPipelineTxService.applyOwnedPublishStep(work(), update);
    }

}
