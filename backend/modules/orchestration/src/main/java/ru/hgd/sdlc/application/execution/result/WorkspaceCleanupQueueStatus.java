package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.List;

public record WorkspaceCleanupQueueStatus(String workerId, String kind, long pending, long failed,
        long unknownAge, Instant oldestEnqueuedAt, List<String> errors) {}
