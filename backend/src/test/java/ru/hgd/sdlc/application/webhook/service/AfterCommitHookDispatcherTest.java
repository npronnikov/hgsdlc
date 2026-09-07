package ru.hgd.sdlc.application.webhook.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;

class AfterCommitHookDispatcherTest {
    private final HookDispatchService hookDispatchService = mock(HookDispatchService.class);
    private final RunWorkflowLockService workflowLock = new RunWorkflowLockService();
    private final AfterCommitHookDispatcher dispatcher = new AfterCommitHookDispatcher(hookDispatchService, workflowLock);

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void dispatchesImmediatelyAndBestEffortWithoutTransaction() {
        UUID runId = UUID.randomUUID();
        doThrow(new RuntimeException("simulated hook failure"))
                .when(hookDispatchService).dispatch(runId, WebhookEvent.RUN_STARTED);

        assertDoesNotThrow(() -> dispatcher.dispatch(runId, WebhookEvent.RUN_STARTED));

        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.RUN_STARTED);
    }

    @Test
    void rolledBackTransactionDoesNotDispatch() {
        UUID runId = UUID.randomUUID();
        beginTransactionSynchronization();

        dispatcher.dispatch(runId, WebhookEvent.GATE_DECIDED);

        verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_DECIDED);
        completeSynchronizations(TransactionSynchronization.STATUS_ROLLED_BACK);
        verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_DECIDED);
    }

    @Test
    void committedAuditInvocationsDispatchExactlyOnceInRegistrationOrder() {
        UUID runId = UUID.randomUUID();
        List<WebhookEvent> observedOrder = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            observedOrder.add(invocation.getArgument(1));
            return null;
        }).when(hookDispatchService).dispatch(org.mockito.ArgumentMatchers.eq(runId),
                org.mockito.ArgumentMatchers.any(WebhookEvent.class));
        beginTransactionSynchronization();

        dispatcher.dispatch(runId, WebhookEvent.RUN_STARTED);
        dispatcher.dispatch(runId, WebhookEvent.GATE_DECIDED);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        completeSynchronizations(TransactionSynchronization.STATUS_COMMITTED);

        assertEquals(List.of(WebhookEvent.RUN_STARTED, WebhookEvent.GATE_DECIDED), observedOrder);
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.RUN_STARTED);
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_DECIDED);
    }

    @Test
    void oneFailedHookDoesNotPreventLaterCommittedEvents() {
        UUID runId = UUID.randomUUID();
        doThrow(new RuntimeException("simulated first hook failure"))
                .when(hookDispatchService).dispatch(runId, WebhookEvent.RUN_STARTED);
        beginTransactionSynchronization();
        dispatcher.dispatch(runId, WebhookEvent.RUN_STARTED);
        dispatcher.dispatch(runId, WebhookEvent.RUN_COMPLETED);

        assertDoesNotThrow(() -> TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit));

        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.RUN_STARTED);
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.RUN_COMPLETED);
    }

    @Test
    void committedHookWaitsForUnlockButRolledBackHookIsDiscarded() {
        UUID runId = UUID.randomUUID();
        workflowLock.withLock(runId, () -> {
            beginTransactionSynchronization();
            dispatcher.dispatch(runId, WebhookEvent.GATE_WAITING);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            clearTransactionSynchronization();
            verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_WAITING);
            beginTransactionSynchronization();
            dispatcher.dispatch(runId, WebhookEvent.GATE_DECIDED);
            completeSynchronizations(TransactionSynchronization.STATUS_ROLLED_BACK);
            clearTransactionSynchronization();
        });
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_WAITING);
        verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_DECIDED);
    }

    private void beginTransactionSynchronization() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private void completeSynchronizations(int completionStatus) {
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCompletion(completionStatus));
    }
}
