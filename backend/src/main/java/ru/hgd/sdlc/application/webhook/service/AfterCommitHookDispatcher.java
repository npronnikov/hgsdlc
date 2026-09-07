package ru.hgd.sdlc.application.webhook.service;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;

/**
 * Schedules best-effort webhook delivery without exposing uncommitted aggregate state.
 */
@Service
public class AfterCommitHookDispatcher {
    private static final Logger log = LoggerFactory.getLogger(AfterCommitHookDispatcher.class);

    private final HookDispatchService hookDispatchService;
    private final RunWorkflowLockService workflowLockService;

    public AfterCommitHookDispatcher(HookDispatchService hookDispatchService, RunWorkflowLockService workflowLockService) {
        this.hookDispatchService = hookDispatchService;
        this.workflowLockService = workflowLockService;
    }

    public void dispatch(UUID runId, WebhookEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            dispatchAfterUnlock(runId, event);
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            log.error("Webhook dispatch skipped because transaction synchronization is unavailable"
                    + " for run {} event {}", runId, event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                dispatchAfterUnlock(runId, event);
            }
        });
    }

    private void dispatchAfterUnlock(UUID runId, WebhookEvent event) {
        workflowLockService.afterUnlock(() -> dispatchBestEffort(runId, event));
    }

    private void dispatchBestEffort(UUID runId, WebhookEvent event) {
        try {
            hookDispatchService.dispatch(runId, event);
        } catch (RuntimeException ex) {
            log.error("Webhook dispatch failed for run {} event {}: {}",
                    runId, event, ex.getMessage(), ex);
        }
    }
}
