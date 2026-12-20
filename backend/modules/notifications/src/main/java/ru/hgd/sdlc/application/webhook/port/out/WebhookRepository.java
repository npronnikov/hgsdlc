package ru.hgd.sdlc.application.webhook.port.out;

import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WebhookRepository {
    List<OutboundHookEntity> findOutboundHooksByProjectId(UUID projectId);
    List<OutboundHookEntity> findOutboundHooksByProjectIdAndEvent(UUID projectId, WebhookEvent event);
    Optional<OutboundHookEntity> findOutboundHookById(UUID id);
    Optional<OutboundHookEntity> findOutboundHookForUpdate(UUID projectId, UUID id);
    Optional<OutboundHookEntity> findOutboundHookByProjectIdAndName(UUID projectId, String name);
    OutboundHookEntity saveOutboundHook(OutboundHookEntity entity);
    void invalidateOutboundHookRecords(UUID hookId);
    void deleteOutboundHook(OutboundHookEntity entity);


    List<RunOutboundHookEntity> findRunOutboundHooks(UUID runId);


    OutboundHookRecordEntity saveOutboundHookRecord(OutboundHookRecordEntity entity);
    List<OutboundHookRecordEntity> findOutboundHookRecords(UUID runId);
}
