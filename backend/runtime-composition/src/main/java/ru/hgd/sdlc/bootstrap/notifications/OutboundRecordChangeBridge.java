package ru.hgd.sdlc.bootstrap.notifications;

import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.application.execution.port.in.RunOutboundRecordChanges;
import ru.hgd.sdlc.application.webhook.event.OutboundRecordsChanged;

public class OutboundRecordChangeBridge {
    private final RunOutboundRecordChanges changes;

    public OutboundRecordChangeBridge(RunOutboundRecordChanges changes) {
        this.changes = changes;
    }

    @EventListener
    public void onRecordsChanged(OutboundRecordsChanged event) {
        changes.record(event.runIds());
    }
}
