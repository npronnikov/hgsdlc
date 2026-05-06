package ru.hgd.sdlc.application.execution.dto;

import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.util.List;

public record AuditQueryResult(
        List<AuditEventEntity> events,
        Long nextCursor,
        boolean hasMore
) {}

