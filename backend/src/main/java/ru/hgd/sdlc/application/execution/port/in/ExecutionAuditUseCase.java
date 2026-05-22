package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionAuditUseCase {
    AuditEventEntity findAuditEvent(UUID runId, UUID eventId);

    List<AuditEventEntity> findAuditEvents(UUID runId);

    long countAuditEvents(UUID runId);

    AuditQueryResult findAuditEvents(
            UUID runId,
            UUID nodeExecutionId,
            String eventType,
            String actorType,
            Long cursor,
            int limit
    );
}
