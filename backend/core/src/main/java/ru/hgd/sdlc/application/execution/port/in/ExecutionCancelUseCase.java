package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public interface ExecutionCancelUseCase {
    RunEntity cancelRun(UUID runId, User user);

    /** Отмена с комментарием: он остаётся в аудите запуска и переходит в журнал действий. */
    default RunEntity cancelRun(UUID runId, User user, String comment) {
        return cancelRun(runId, user);
    }
}
