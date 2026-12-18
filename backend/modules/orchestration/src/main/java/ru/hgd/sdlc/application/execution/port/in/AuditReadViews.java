package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import java.util.List;
import java.util.UUID;

public interface AuditReadViews {
    AuditView findAuditView(UUID runId, UUID eventId);
    List<AuditView> findAuditViews(UUID runId);
    long countAuditEvents(UUID runId);
    AuditPageView findAuditPage(UUID runId, UUID nodeExecutionId, String eventType, String actorType,
            Long cursor, int limit);
}
