package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record RunListFilter(UUID teamId, UUID projectId, String createdBy, Set<RunStatus> statuses,
                            String searchText, Boolean debugMode, Instant beforeCreatedAt, UUID beforeId) {
    public RunListFilter(UUID teamId, UUID projectId, String createdBy, Set<RunStatus> statuses,
                         String searchText, Boolean debugMode) {
        this(teamId, projectId, createdBy, statuses, searchText, debugMode, null, null);
    }
}
