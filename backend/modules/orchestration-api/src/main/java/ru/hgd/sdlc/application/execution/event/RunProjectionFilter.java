package ru.hgd.sdlc.application.execution.event;

import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Set;
import java.util.UUID;

/** Normalized subscription selection. List filters use the same semantics as GET /api/runs. */
public record RunProjectionFilter(Set<UUID> runIds, Set<UUID> projectIds, String createdBy,
                                  Set<RunStatus> statuses, String search, Boolean debugMode,
                                  String flowCanonicalName, int page, int size) {
    public RunProjectionFilter {
        runIds = runIds == null ? Set.of() : Set.copyOf(runIds);
        projectIds = projectIds == null ? Set.of() : Set.copyOf(projectIds);
        statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
        if (runIds.size() > 100 || projectIds.size() > 20) {
            throw new ValidationException("Too many Run or project identifiers in event subscription");
        }
        if (page < 0 || size < 1 || size > 200 || (long) page * size > Integer.MAX_VALUE) {
            throw new ValidationException("Invalid Run event subscription page or size");
        }
        if (!runIds.isEmpty() && (createdBy != null || !statuses.isEmpty() || search != null
                || debugMode != null || flowCanonicalName != null || page != 0)) {
            throw new ValidationException("Run ID subscriptions cannot use Run list filters");
        }
        if (search != null && search.length() > 512) {
            throw new ValidationException("Run search exceeds 512 characters");
        }
    }

    public boolean detail() {
        return !runIds.isEmpty();
    }

    public boolean potentiallyIncludes(UUID runId, UUID projectId) {
        return (runIds.isEmpty() || runIds.contains(runId)) && (projectIds.isEmpty() || projectIds.contains(projectId));
    }
}
