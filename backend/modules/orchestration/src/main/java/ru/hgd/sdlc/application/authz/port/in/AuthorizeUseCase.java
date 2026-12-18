package ru.hgd.sdlc.application.authz.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.UUID;

// Narrow authz port: assistant depends on port.in, not the concrete AuthorizationService.
public interface AuthorizeUseCase extends AuthorizationViews {

    ru.hgd.sdlc.domain.execution.GateInstanceEntity requireGateRespond(UUID gateId, User user);

    RunEntity requireRunView(UUID runId, User user);

    Project requireProjectView(UUID projectId, User user);

    void requireCatalogView(User user);

    void requireSettingsView(User user);

    void requireUsersManage(User user);

    boolean isPlatformOperator(User user);

    boolean canViewAnalytics(User user);

    List<Project> listAccessibleProjects(User user);

    List<RunScheduleEntity> listAccessibleSchedules(User user, UUID projectId);

    default RunView requireRunViewSnapshot(UUID runId, User user) {
        return RuntimeViewMapper.run(requireRunView(runId, user));
    }

    default GateView requireGateRespondSnapshot(UUID gateId, User user) {
        return RuntimeViewMapper.gate(requireGateRespond(gateId, user));
    }

    default List<ScheduleView> listAccessibleScheduleViews(User user, UUID projectId) {
        return listAccessibleSchedules(user, projectId).stream().map(RuntimeViewMapper::schedule).toList();
    }
}
