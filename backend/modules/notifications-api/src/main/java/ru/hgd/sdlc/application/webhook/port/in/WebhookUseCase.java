package ru.hgd.sdlc.application.webhook.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface WebhookUseCase {
    List<HookView> listOutbound(UUID projectId);
    HookView createOutbound(UUID projectId, String name, String displayName, String url, String method,
                            String event, String headerName, String token);
    HookView getOutbound(UUID projectId, UUID id);
    HookView updateOutbound(UUID projectId, UUID id, String name, String displayName, String url, String method,
                            String event, String headerName, String token);
    int resumeOutbound(UUID projectId, UUID id);
    void deleteOutbound(UUID projectId, UUID id);
    WebhookSettings settings(UUID projectId);
    WebhookSettings updateSettings(UUID projectId, boolean enabled);
    List<DeliveryRecord> listRecords(UUID runId);

    record HookView(UUID id, String name, String displayName, String url, String method, String event,
                    String headerName, boolean tokenMasked, Instant createdAt, long pausedDeliveriesCount) {}
    record DeliveryRecord(UUID id, UUID runId, UUID hookId, String hookName, String event, String payloadJson,
                          Integer httpStatus, String error, Instant firedAt) {}
    record WebhookSettings(boolean outboundEnabled) {}
}
