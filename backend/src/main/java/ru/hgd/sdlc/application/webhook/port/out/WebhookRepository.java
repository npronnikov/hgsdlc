package ru.hgd.sdlc.application.webhook.port.out;

import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WebhookRepository {
    List<OutboundHookEntity> findAllOutboundHooks();
    Optional<OutboundHookEntity> findOutboundHookById(UUID id);
    Optional<OutboundHookEntity> findOutboundHookByName(String name);
    List<OutboundHookEntity> findOutboundHooksByIdInAndEvent(List<UUID> ids, WebhookEvent event);
    OutboundHookEntity saveOutboundHook(OutboundHookEntity entity);
    void deleteOutboundHook(OutboundHookEntity entity);


    RunOutboundHookEntity saveRunOutboundHook(RunOutboundHookEntity entity);
    List<RunOutboundHookEntity> findRunOutboundHooks(UUID runId);


    OutboundHookRecordEntity saveOutboundHookRecord(OutboundHookRecordEntity entity);
    List<OutboundHookRecordEntity> findOutboundHookRecords(UUID runId);
}
