package ru.hgd.sdlc.application.webhook.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.UUID;

/** Persists work in the business transaction and preserves immediate dispatch after commit and workflow unlock. */
@Service
public class AfterCommitHookDispatcher implements NotificationDispatch {
    private static final Logger log = LoggerFactory.getLogger(AfterCommitHookDispatcher.class);
    private final HookDispatchService deliveries;
    private final NotificationContext context;

    public AfterCommitHookDispatcher(HookDispatchService deliveries, NotificationContext context) {
        this.deliveries = deliveries;
        this.context = context;
    }

    @Override public void dispatch(UUID runId, WebhookEvent event) {
        boolean transactional = TransactionSynchronizationManager.isActualTransactionActive();
        if (transactional && !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Notification enqueue requires transaction synchronization");
        }
        var ids = deliveries.enqueue(runId, event);
        if (ids.isEmpty()) return;
        Runnable deliver = () -> context.afterWorkflowUnlock(() -> {
            try {
                deliveries.deliver(ids);
            } catch (RuntimeException unavailable) {
                log.warn("Immediate notification delivery deferred for Run {} ({})", runId, unavailable.getClass().getSimpleName());
            }
        });
        if (transactional) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { deliver.run(); }
            });
        } else {
            deliver.run();
        }
    }
}
