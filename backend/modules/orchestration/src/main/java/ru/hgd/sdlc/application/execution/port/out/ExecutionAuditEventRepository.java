package ru.hgd.sdlc.application.execution.port.out;

import org.springframework.data.domain.Pageable;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionAuditEventRepository {
    Optional<AuditEventEntity> findById(UUID id);

    AuditEventEntity save(AuditEventEntity event);

    List<AuditEventEntity> findByRunIdOrderBySequenceNoAsc(UUID runId);

    List<AuditEventEntity> findByRunIdAndEventTypeInOrderBySequenceNoAsc(UUID runId, Collection<String> eventTypes);

    List<AuditEventEntity> findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
            UUID runId, String eventType, long sequenceNo);

    List<AuditEventEntity> findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
            UUID runId, Collection<String> eventTypes, Collection<UUID> executionIds);

    Optional<AuditEventEntity> findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
            UUID runId, String eventType, UUID executionId);

    List<AuditEventEntity> findByRunIdAndGateIdAndEventTypeOrderBySequenceNoAsc(
            UUID runId, UUID gateId, String eventType);

    long countByRunId(UUID runId);

    long countByEventTimeGreaterThanEqual(Instant eventTime);

    long countByEventTimeGreaterThanEqualAndProjectTeamId(Instant eventTime, UUID teamId);

    Optional<AuditEventEntity> findByIdAndRunId(UUID id, UUID runId);

    Optional<AuditEventEntity> findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(UUID runId, String eventType);

    boolean existsByRunIdAndEventType(UUID runId, String eventType);

    void deleteByRunIdIn(Collection<UUID> runIds);

    List<RunLastActivity> findMaxEventTimeGroupedByRunId();

    record RunLastActivity(UUID runId, Instant maxEventTime) {}

    List<AuditEventEntity> queryFiltered(
            UUID runId,
            UUID nodeExecutionId,
            String eventType,
            ActorType actorType,
            Long cursor,
            Pageable pageable
    );
}
