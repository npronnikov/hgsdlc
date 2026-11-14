package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class WebhookRepositoryImpl implements WebhookRepository {
    private final OutboundHookJpaRepository outboundHooks;
    private final RunOutboundHookJpaRepository runOutboundHooks;
    private final OutboundHookRecordJpaRepository outboundRecords;

    public WebhookRepositoryImpl(
            OutboundHookJpaRepository outboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            OutboundHookRecordJpaRepository outboundRecords
    ) {
        this.outboundHooks = outboundHooks;
        this.runOutboundHooks = runOutboundHooks;
        this.outboundRecords = outboundRecords;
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
    public Optional<OutboundHookEntity> findOutboundHookByProjectIdAndName(UUID projectId, String name) {
        return outboundHooks.findByProjectIdAndName(projectId, name);
    }

    @Override
    public OutboundHookEntity saveOutboundHook(OutboundHookEntity entity) {
        return outboundHooks.save(entity);
    }

    @Override
    public void deleteOutboundHook(OutboundHookEntity entity) {
        outboundHooks.delete(entity);
    }


    @Override
    public List<RunOutboundHookEntity> findRunOutboundHooks(UUID runId) {
        return runOutboundHooks.findByRunId(runId);
    }


    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OutboundHookRecordEntity saveOutboundHookRecord(OutboundHookRecordEntity entity) {
        return outboundRecords.save(entity);
    }

    @Override
    public List<OutboundHookRecordEntity> findOutboundHookRecords(UUID runId) {
        return outboundRecords.findByRunIdOrderByFiredAtDesc(runId);
    }
}
