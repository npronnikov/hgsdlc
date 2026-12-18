package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;

import java.util.UUID;

public interface DebugContinuationCommands extends DebugContinuationPublicCommands {
    DebugContinuationOperation continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user, String authorization);

    DebugContinuationOperation retryRestore(UUID runId, UUID operationId, User user, String authorization);

    DebugContinuationEntity current(UUID runId, User user);

    default DebugContinuationOperation currentView(UUID runId, User user) {
        return DebugContinuationOperation.from(current(runId, user));
    }
}
