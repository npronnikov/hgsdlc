package ru.hgd.sdlc.application.webhook.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

class AfterCommitHookDispatcherTest {
    private final HookDispatchService service = mock(HookDispatchService.class);
    private final NotificationContext context = mock(NotificationContext.class);
    private final AfterCommitHookDispatcher dispatcher = new AfterCommitHookDispatcher(service, context);
    private final UUID run = UUID.randomUUID();
    private final List<UUID> first = List.of(UUID.randomUUID());
    private final List<UUID> second = List.of(UUID.randomUUID());

    @BeforeEach void setUp() {
        when(service.enqueue(run, WebhookEvent.RUN_STARTED)).thenReturn(first);
        when(service.enqueue(run, WebhookEvent.GATE_DECIDED)).thenReturn(second);
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; })
                .when(context).afterWorkflowUnlock(any());
    }

    @AfterEach void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test void immediateDeliveryFailureDoesNotHideDurableWork() {
        doThrow(new RuntimeException("delivery unavailable")).when(service).deliver(first);
        assertDoesNotThrow(() -> dispatcher.dispatch(run, WebhookEvent.RUN_STARTED));
        verify(service).enqueue(run, WebhookEvent.RUN_STARTED);
        verify(service).deliver(first);
    }

    @Test void rollbackNeverDelivers() {
        begin();
        dispatcher.dispatch(run, WebhookEvent.RUN_STARTED);
        verify(service).enqueue(run, WebhookEvent.RUN_STARTED);
        verify(service, never()).deliver(first);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(callback -> callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verify(service, never()).deliver(first);
    }

    @Test void committedEventsDispatchInRegistrationOrderEvenAfterFirstError() {
        doThrow(new RuntimeException("delivery unavailable")).when(service).deliver(first);
        begin();
        dispatcher.dispatch(run, WebhookEvent.RUN_STARTED);
        dispatcher.dispatch(run, WebhookEvent.GATE_DECIDED);
        assertDoesNotThrow(() -> TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit));
        var order = inOrder(service);
        order.verify(service).enqueue(run, WebhookEvent.RUN_STARTED);
        order.verify(service).enqueue(run, WebhookEvent.GATE_DECIDED);
        order.verify(service).deliver(first);
        order.verify(service).deliver(second);
    }

    @Test void immediateCommittedDeliveryAwaitsWorkflowUnlock() {
        List<Runnable> awaitingUnlock = new ArrayList<>();
        doAnswer(call -> { awaitingUnlock.add(call.getArgument(0)); return null; })
                .when(context).afterWorkflowUnlock(any());
        begin();
        dispatcher.dispatch(run, WebhookEvent.RUN_STARTED);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(service, never()).deliver(first);
        awaitingUnlock.forEach(Runnable::run);
        verify(service).deliver(first);
    }

    private void begin() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }
}
