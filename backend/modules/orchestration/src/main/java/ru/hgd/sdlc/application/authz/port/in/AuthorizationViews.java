package ru.hgd.sdlc.application.authz.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.UUID;

/** Actor access decisions used outside the execution owner, with detached runtime projections. */
public interface AuthorizationViews {
    RunView requireRunViewSnapshot(UUID runId, User user);
    RunView requireRunOperateSnapshot(UUID runId, User user);
    GateView requireGateRespondSnapshot(UUID gateId, User user);
    ScheduleView requireScheduleOperateSnapshot(UUID scheduleId, User user);
    List<ScheduleView> listAccessibleScheduleViews(User user, UUID projectId);
    Project requireProjectView(UUID projectId, User user);
    List<Project> listAccessibleProjects(User user);
    void requireCatalogView(User user);
    void requireCatalogEdit(User user);
    void requireSettingsView(User user);
    void requireUsersManage(User user);
    boolean isPlatformOperator(User user);
    boolean canViewAnalytics(User user);
    boolean canViewAppLogs(User user);
}
