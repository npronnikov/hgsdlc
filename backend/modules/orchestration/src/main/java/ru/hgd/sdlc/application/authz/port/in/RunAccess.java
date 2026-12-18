package ru.hgd.sdlc.application.authz.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Execution access decisions supplied by the composed identity/project/run policy implementation. */
public interface RunAccess extends AuthorizeUseCase, ProjectAccess {
    void requireAuthenticated(User user, String message);
    RunEntity requireRunOperate(UUID runId, User user);
    RunScheduleEntity requireScheduleOperate(UUID scheduleId, User user);
    void requireCatalogEdit(User user);
    List<RunEntity> listAccessibleDebugRuns(User user, String canonicalName, int limit);
    List<GateInstanceEntity> listAccessibleOpenGates(User user, Collection<GateStatus> statuses);

    default RunView requireRunOperateSnapshot(UUID runId, User user) {
        return RuntimeViewMapper.run(requireRunOperate(runId, user));
    }

    default ScheduleView requireScheduleOperateSnapshot(UUID scheduleId, User user) {
        return RuntimeViewMapper.schedule(requireScheduleOperate(scheduleId, user));
    }
}
