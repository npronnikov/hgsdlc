package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.auth.User;
import java.util.UUID;

public interface RunCancellationViews {
    RunView cancelRunView(UUID runId, User actor);
}
