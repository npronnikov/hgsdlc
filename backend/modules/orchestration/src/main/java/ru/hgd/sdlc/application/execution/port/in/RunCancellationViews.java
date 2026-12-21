package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.auth.User;
import java.util.UUID;

public interface RunCancellationViews {
    RunView cancelRunView(UUID runId, User actor);

    /** Отмена с комментарием: он остаётся в аудите запуска и переходит в журнал действий. */
    default RunView cancelRunView(UUID runId, User actor, String comment) {
        return cancelRunView(runId, actor);
    }
}
