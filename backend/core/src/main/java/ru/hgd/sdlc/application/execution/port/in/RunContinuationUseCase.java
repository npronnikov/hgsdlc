package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public interface RunContinuationUseCase {
    RunEntity resumeRun(UUID runId, User user, String authorization);

    RunEntity retryRunAndDispatch(UUID runId, User user, String authorization);

    RunEntity recoverCrashedRun(UUID runId, User user, String authorization);

    RunEntity retryPublish(UUID runId, User user, String authorization);
}
