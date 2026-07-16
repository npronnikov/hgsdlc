package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;

public record GateChatSessionInfoResult(
        String sessionId,
        UUID nodeExecutionId,
        String nodeId,
        int attemptNo,
        Instant startedAt,
        String label
) {
}
