package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface DebugContinuationOptions {
    DebugContinuationOptionsResult options(UUID runId, String nodeId, String authorization, User actor);
}
