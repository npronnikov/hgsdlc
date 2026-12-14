package ru.hgd.sdlc.application.authz.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.UUID;

// Narrow authz port: assistant depends on port.in, not the concrete AuthorizationService.
public interface AuthorizeUseCase {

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
}
