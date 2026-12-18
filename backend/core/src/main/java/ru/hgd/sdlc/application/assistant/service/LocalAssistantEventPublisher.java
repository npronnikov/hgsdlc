package ru.hgd.sdlc.application.assistant.service;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;

/** Preserves standalone's existing owner-scoped, after-commit wire fan-out. */
public final class LocalAssistantEventPublisher implements AssistantEventPublisher {
    private final AssistantEventBus bus;

    public LocalAssistantEventPublisher(AssistantEventBus bus) {
        this.bus = bus;
    }

    @Override
    public void publish(AssistantChangedEvent change, String localWireData) {
        var event = new AssistantEventBus.Event(change.type(), localWireData);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            bus.publish(change.ownerUserId(), event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                bus.publish(change.ownerUserId(), event);
            }
        });
    }
}
