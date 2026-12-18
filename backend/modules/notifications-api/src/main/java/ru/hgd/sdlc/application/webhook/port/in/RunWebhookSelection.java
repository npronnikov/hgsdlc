package ru.hgd.sdlc.application.webhook.port.in;

import java.util.List;
import java.util.UUID;

public interface RunWebhookSelection {
    List<UUID> outboundHookIds(UUID runId);
}
