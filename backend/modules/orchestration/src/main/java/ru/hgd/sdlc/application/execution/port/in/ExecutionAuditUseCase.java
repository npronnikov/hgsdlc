package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionAuditUseCase extends AuditReadViews {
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

    @Transactional(readOnly = true)
    default AuditView findAuditView(UUID runId, UUID eventId) {
        return RuntimeViewMapper.audit(findAuditEvent(runId, eventId));
    }

    @Transactional(readOnly = true)
    default List<AuditView> findAuditViews(UUID runId) {
        return findAuditEvents(runId).stream().map(RuntimeViewMapper::audit).toList();
    }

    @Transactional(readOnly = true)
    default AuditPageView findAuditPage(UUID runId, UUID nodeExecutionId, String eventType,
            String actorType, Long cursor, int limit) {
        return RuntimeViewMapper.auditPage(findAuditEvents(runId, nodeExecutionId, eventType, actorType, cursor, limit));
    }
}
