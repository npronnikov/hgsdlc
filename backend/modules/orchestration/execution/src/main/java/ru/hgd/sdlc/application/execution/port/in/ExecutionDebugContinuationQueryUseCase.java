package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface ExecutionDebugContinuationQueryUseCase extends DebugContinuationOptions {
    DebugContinuationOptionsResult optionsForOperation(UUID runId, String nodeId, User actor);

    Context contextForView(UUID runId, String nodeId, User actor);

    record Context(DebugContinuationOptionsResult options, DebugContinuationOperation operation) {}
}
