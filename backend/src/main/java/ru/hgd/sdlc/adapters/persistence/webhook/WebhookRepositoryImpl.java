package ru.hgd.sdlc.adapters.persistence.webhook;

import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.InboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunInboundHookEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

@Transactional
public class WebhookRepositoryImpl implements WebhookRepository {
    private final OutboundHookJpaRepository outboundHooks;
    private final InboundHookJpaRepository inboundHooks;
    private final RunOutboundHookJpaRepository runOutboundHooks;
    private final RunInboundHookJpaRepository runInboundHooks;
    private final OutboundHookRecordJpaRepository outboundRecords;

    public WebhookRepositoryImpl(
            OutboundHookJpaRepository outboundHooks,
            InboundHookJpaRepository inboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            RunInboundHookJpaRepository runInboundHooks,
            OutboundHookRecordJpaRepository outboundRecords
    ) {
        this.outboundHooks = outboundHooks;
        this.inboundHooks = inboundHooks;
        this.runOutboundHooks = runOutboundHooks;
        this.runInboundHooks = runInboundHooks;
        this.outboundRecords = outboundRecords;
    }

    @Override
    public List<OutboundHookEntity> findAllOutboundHooks() {
        return outboundHooks.findAllByOrderByCreatedAtDesc();
    }

    @Override
    public Optional<OutboundHookEntity> findOutboundHookById(UUID id) {
        return outboundHooks.findById(id);
    }

    @Override
    public Optional<OutboundHookEntity> findOutboundHookByName(String name) {
        return outboundHooks.findByName(name);
    }

    @Override
    public List<OutboundHookEntity> findOutboundHooksByIdInAndEvent(List<UUID> ids, WebhookEvent event) {
        return outboundHooks.findByIdInAndEvent(ids, event);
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
    public List<InboundHookEntity> findAllInboundHooks() {
        return inboundHooks.findAllByOrderByCreatedAtDesc();
    }

    @Override
    public Optional<InboundHookEntity> findInboundHookById(UUID id) {
        return inboundHooks.findById(id);
    }

    @Override
    public Optional<InboundHookEntity> findInboundHookByName(String name) {
        return inboundHooks.findByName(name);
    }

    @Override
    public InboundHookEntity saveInboundHook(InboundHookEntity entity) {
        return inboundHooks.save(entity);
    }

    @Override
    public void deleteInboundHook(InboundHookEntity entity) {
        inboundHooks.delete(entity);
    }

    @Override
    public RunOutboundHookEntity saveRunOutboundHook(RunOutboundHookEntity entity) {
        return runOutboundHooks.save(entity);
    }

    @Override
    public List<RunOutboundHookEntity> findRunOutboundHooks(UUID runId) {
        return runOutboundHooks.findByRunId(runId);
    }

    @Override
    public Optional<RunInboundHookEntity> findRunInboundHook(UUID runId, UUID hookId) {
        return runInboundHooks.findByRunIdAndHookId(runId, hookId);
    }

    @Override
    public List<RunInboundHookEntity> findRunInboundHooks(UUID runId) {
        return runInboundHooks.findByRunIdOrderByUpdatedAtDesc(runId);
    }

    @Override
    public RunInboundHookEntity saveRunInboundHook(RunInboundHookEntity entity) {
        return runInboundHooks.save(entity);
    }

    @Override
    public OutboundHookRecordEntity saveOutboundHookRecord(OutboundHookRecordEntity entity) {
        return outboundRecords.save(entity);
    }

    @Override
    public List<OutboundHookRecordEntity> findOutboundHookRecords(UUID runId) {
        return outboundRecords.findByRunIdOrderByFiredAtDesc(runId);
    }

    @Override
    public void deleteRunDataByRunIds(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return;
        }
        outboundRecords.deleteByRunIdIn(runIds);
        runInboundHooks.deleteByRunIdIn(runIds);
        runOutboundHooks.deleteByRunIdIn(runIds);
    }
}
