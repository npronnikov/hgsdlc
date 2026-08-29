package ru.hgd.sdlc.application.webhook.service;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

/**
 * Schedules best-effort webhook delivery without exposing uncommitted aggregate state.
 */
@Service
public class AfterCommitHookDispatcher {
    private static final Logger log = LoggerFactory.getLogger(AfterCommitHookDispatcher.class);

    private final HookDispatchService hookDispatchService;

    public AfterCommitHookDispatcher(HookDispatchService hookDispatchService) {
        this.hookDispatchService = hookDispatchService;
    }

    public void dispatch(UUID runId, WebhookEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            dispatchBestEffort(runId, event);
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
                dispatchBestEffort(runId, event);
            }
        });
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
