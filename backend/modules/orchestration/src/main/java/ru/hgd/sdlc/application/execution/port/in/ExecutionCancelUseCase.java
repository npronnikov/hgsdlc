package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public interface ExecutionCancelUseCase extends RunCancellationViews {
    RunEntity cancelRun(UUID runId, User user);

    /** Отмена с комментарием: он остаётся в аудите запуска и переходит в журнал действий. */
    default RunEntity cancelRun(UUID runId, User user, String comment) {
        return cancelRun(runId, user);
    }

    @Override
    default RunView cancelRunView(UUID runId, User user) {
        return RuntimeViewMapper.run(cancelRun(runId, user));
    }

    @Override
    default RunView cancelRunView(UUID runId, User user, String comment) {
        return RuntimeViewMapper.run(cancelRun(runId, user, comment));
    }
}
