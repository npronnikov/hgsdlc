package ru.hgd.sdlc.application.execution.acp;

import java.util.UUID;

/** Identity of the attempt whose workspace and session are used for an ACP turn. */
public record AcpAttemptContext(UUID id, String nodeId, int attemptNo) {
}
