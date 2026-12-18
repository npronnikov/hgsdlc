package ru.hgd.sdlc.application.execution.event;

import java.util.Set;

public record WorkspaceCleanupQueued(Set<String> workerIds) {
    public WorkspaceCleanupQueued {
        workerIds = Set.copyOf(workerIds);
    }
}
