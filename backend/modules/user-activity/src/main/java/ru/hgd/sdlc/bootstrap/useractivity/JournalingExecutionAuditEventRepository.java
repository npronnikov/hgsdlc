package ru.hgd.sdlc.bootstrap.useractivity;

import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;
import org.springframework.data.domain.Pageable;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Декоратор хранилища аудита запусков: сохраняет событие как прежде и передаёт его в мост
 * журнала действий. Аудит запуска — единственная точка, через которую проходят системные
 * события (жизненный цикл, гейты, агент, публикация), поэтому мост стоит именно здесь.
 */
public class JournalingExecutionAuditEventRepository implements ExecutionAuditEventRepository {

    private final ExecutionAuditEventRepository delegate;
    private final RunAuditJournalBridge bridge;

    public JournalingExecutionAuditEventRepository(ExecutionAuditEventRepository delegate, RunAuditJournalBridge bridge) {
        this.delegate = delegate;
        this.bridge = bridge;
    }

    @Override
    public AuditEventEntity save(AuditEventEntity event) {
        AuditEventEntity saved = delegate.save(event);
        bridge.forward(saved);
        return saved;
    }

    @Override
    public Optional<AuditEventEntity> findById(UUID id) {
        return delegate.findById(id);
    }

    @Override
    public List<AuditEventEntity> findByRunIdOrderBySequenceNoAsc(UUID runId) {
        return delegate.findByRunIdOrderBySequenceNoAsc(runId);
    }

    @Override
    public List<AuditEventEntity> findByRunIdAndEventTypeInOrderBySequenceNoAsc(UUID runId, Collection<String> eventTypes) {
        return delegate.findByRunIdAndEventTypeInOrderBySequenceNoAsc(runId, eventTypes);
    }

    @Override
    public List<AuditEventEntity> findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
            UUID runId, String eventType, long sequenceNo) {
        return delegate.findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(runId, eventType, sequenceNo);
    }

    @Override
    public List<AuditEventEntity> findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
            UUID runId, Collection<String> eventTypes, Collection<UUID> executionIds) {
        return delegate.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(runId, eventTypes, executionIds);
    }

    @Override
    public Optional<AuditEventEntity> findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
            UUID runId, String eventType, UUID executionId) {
        return delegate.findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(runId, eventType, executionId);
    }

    @Override
    public List<AuditEventEntity> findByRunIdAndGateIdAndEventTypeOrderBySequenceNoAsc(
            UUID runId, UUID gateId, String eventType) {
        return delegate.findByRunIdAndGateIdAndEventTypeOrderBySequenceNoAsc(runId, gateId, eventType);
    }

    @Override
    public long countByRunId(UUID runId) {
        return delegate.countByRunId(runId);
    }

    @Override
    public long countByEventTimeGreaterThanEqual(Instant eventTime) {
        return delegate.countByEventTimeGreaterThanEqual(eventTime);
    }

    @Override
    public long countByEventTimeGreaterThanEqualAndProjectTeamId(Instant eventTime, UUID teamId) {
        return delegate.countByEventTimeGreaterThanEqualAndProjectTeamId(eventTime, teamId);
    }

    @Override
    public Optional<AuditEventEntity> findByIdAndRunId(UUID id, UUID runId) {
        return delegate.findByIdAndRunId(id, runId);
    }

    @Override
    public Optional<AuditEventEntity> findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(UUID runId, String eventType) {
        return delegate.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, eventType);
    }

    @Override
    public boolean existsByRunIdAndEventType(UUID runId, String eventType) {
        return delegate.existsByRunIdAndEventType(runId, eventType);
    }

    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        delegate.deleteByRunIdIn(runIds);
    }

    @Override
    public List<RunLastActivity> findMaxEventTimeGroupedByRunId() {
        return delegate.findMaxEventTimeGroupedByRunId();
    }

    @Override
    public List<AuditEventEntity> queryFiltered(UUID runId, UUID nodeExecutionId, String eventType,
                                                 ActorType actorType, Long cursor, Pageable pageable) {
        return delegate.queryFiltered(runId, nodeExecutionId, eventType, actorType, cursor, pageable);
    }
}
