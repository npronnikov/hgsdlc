package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.webhook.event.OutboundRecordsChanged;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class WebhookRepositoryImpl implements WebhookRepository {
    private final OutboundHookJpaRepository outboundHooks;
    private final RunOutboundHookJpaRepository runOutboundHooks;
    private final OutboundHookRecordJpaRepository outboundRecords;
    private final ApplicationEventPublisher events;

    public WebhookRepositoryImpl(
            OutboundHookJpaRepository outboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            OutboundHookRecordJpaRepository outboundRecords,
            ApplicationEventPublisher events
    ) {
        this.outboundHooks = outboundHooks;
        this.runOutboundHooks = runOutboundHooks;
        this.outboundRecords = outboundRecords;
        this.events = events;
    }

    @Override
    public List<OutboundHookEntity> findOutboundHooksByProjectId(UUID projectId) {
        return outboundHooks.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Override
    public List<OutboundHookEntity> findOutboundHooksByProjectIdAndEvent(UUID projectId, WebhookEvent event) {
        return outboundHooks.findByProjectIdAndEvent(projectId, event);
    }

    @Override
    public Optional<OutboundHookEntity> findOutboundHookById(UUID id) {
        return outboundHooks.findById(id);
    }

    @Override
    public Optional<OutboundHookEntity> findOutboundHookForUpdate(UUID projectId, UUID id) {
        return outboundHooks.findForUpdate(projectId, id);
    }

    @Override
    public Optional<OutboundHookEntity> findOutboundHookByProjectIdAndName(UUID projectId, String name) {
        return outboundHooks.findByProjectIdAndName(projectId, name);
    }

    @Override
    public OutboundHookEntity saveOutboundHook(OutboundHookEntity entity) {
        return outboundHooks.save(entity);
    }

    @Override
    @Transactional
    public void invalidateOutboundHookRecords(UUID hookId) {
        Set<UUID> affected = outboundRecords.findRunIdsByHookId(hookId);
        if (!affected.isEmpty()) events.publishEvent(new OutboundRecordsChanged(affected));
    }

    @Override
    @Transactional
    public void deleteOutboundHook(OutboundHookEntity entity) {
        invalidateOutboundHookRecords(entity.getId());
        outboundHooks.delete(entity);
    }


    @Override
    public List<RunOutboundHookEntity> findRunOutboundHooks(UUID runId) {
        return runOutboundHooks.findByRunId(runId);
    }


    @Override
    @Transactional
    public OutboundHookRecordEntity saveOutboundHookRecord(OutboundHookRecordEntity entity) {
        var saved = outboundRecords.save(entity);
        events.publishEvent(new OutboundRecordsChanged(Set.of(saved.getRunId())));
        return saved;
    }

    @Override
    public List<OutboundHookRecordEntity> findOutboundHookRecords(UUID runId) {
        return outboundRecords.findByRunIdOrderByFiredAtDesc(runId);
    }
}
