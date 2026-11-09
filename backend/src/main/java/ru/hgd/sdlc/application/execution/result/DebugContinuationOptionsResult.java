package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DebugContinuationOptionsResult(boolean compatible, String reason,
        List<String> changedPaths, Long draftResourceVersion, long runResourceVersion,
        List<Attempt> attempts) {
    public record Attempt(UUID nodeExecutionId, int attemptNo, String status,
            Instant startedAt, String preAttemptSha, boolean available, String reason) {}
}
