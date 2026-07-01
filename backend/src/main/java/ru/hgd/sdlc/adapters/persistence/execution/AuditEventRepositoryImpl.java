package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class AuditEventRepositoryImpl implements ExecutionAuditEventRepository {
    private final AuditEventJpaRepository repository;
    public AuditEventRepositoryImpl(AuditEventJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<AuditEventEntity> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public AuditEventEntity save(AuditEventEntity event) {
        return repository.save(event);
    }
    @Override
    public List<AuditEventEntity> findByRunIdOrderBySequenceNoAsc(UUID runId) {
        return repository.findByRunIdOrderBySequenceNoAsc(runId);
    }
    @Override
    public long countByRunId(UUID runId) {
        return repository.countByRunId(runId);
    }
    @Override
    public long countByEventTimeGreaterThanEqual(Instant eventTime) {
        return repository.countByEventTimeGreaterThanEqual(eventTime);
    }

    @Override
    public long countByEventTimeGreaterThanEqualAndProjectTeamId(Instant eventTime, UUID teamId) {
        return repository.countByEventTimeGreaterThanEqualAndProjectTeamId(eventTime, teamId);
    }

    @Override
    public Optional<AuditEventEntity> findByIdAndRunId(UUID id, UUID runId) {
        return repository.findByIdAndRunId(id, runId);
    }
    @Override
    public Optional<AuditEventEntity> findFirstByRunIdOrderBySequenceNoDesc(UUID runId) {
        return repository.findFirstByRunIdOrderBySequenceNoDesc(runId);
    }
    @Override
    public Optional<AuditEventEntity> findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(UUID runId, String eventType) {
        return repository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, eventType);
    }
    @Override
    public boolean existsByRunIdAndEventType(UUID runId, String eventType) {
        return repository.existsByRunIdAndEventType(runId, eventType);
    }
    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        repository.deleteByRunIdIn(runIds);
    }
    @Override
    public List<AuditEventEntity> queryFiltered(
            UUID runId,
            UUID nodeExecutionId,
            String eventType,
            ActorType actorType,
            Long cursor,
            Pageable pageable
    ) {
        return repository.queryFiltered(runId, nodeExecutionId, eventType, actorType, cursor, pageable);
    }
}
