package ru.hgd.sdlc.eventstream;

import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

public final class LocalRunEventReceiver {
    private final RunEventFeed feed;
    private final boolean enabled;

    public LocalRunEventReceiver(RunEventFeed feed, boolean enabled) {
        this.feed = feed;
        this.enabled = enabled;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void receive(RunChangedEvent change) {
        if (enabled) {
            feed.accept(change);
        }
    }
}
