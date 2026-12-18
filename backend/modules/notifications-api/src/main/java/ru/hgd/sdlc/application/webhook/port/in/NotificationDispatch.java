package ru.hgd.sdlc.application.webhook.port.in;

import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import java.util.UUID;

/** Records a durable notification in the caller's business transaction. */
public interface NotificationDispatch {
    void dispatch(UUID runId, WebhookEvent event);
}
