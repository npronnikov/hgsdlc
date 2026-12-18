package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;

import java.util.UUID;

public interface RunContinuationUseCase {
    RunView resumeRun(UUID runId, User user, String authorization);

    RunView retryRunAndDispatch(UUID runId, User user, String authorization);

    RunView recoverCrashedRun(UUID runId, User user, String authorization);

    RunView retryPublish(UUID runId, User user, String authorization);
}
