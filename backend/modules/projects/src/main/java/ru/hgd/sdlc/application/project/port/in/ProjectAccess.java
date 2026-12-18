package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.UUID;

/** Project-scoped policy evaluated against the current actor and project membership. */
public interface ProjectAccess {
    List<Project> listAccessibleProjects(User user);
    UUID resolveProjectTeamIdForCreate(User user, UUID requestedTeamId);
    Project requireProjectView(UUID projectId, User user);
    Project requireProjectEdit(UUID projectId, User user);
    Project requireProjectExternalGateManage(UUID projectId, User user);
    Project requireProjectMcpManage(UUID projectId, User user);
    Project requireProjectWebhookManage(UUID projectId, User user);
    Project requireProjectRulesEdit(UUID projectId, User user);
    Project requireProjectPublicationTemplateEdit(UUID projectId, User user);
    Project requireProjectArchive(UUID projectId, User user);
    Project requireLaunchFromProductUi(UUID projectId, User user);
    Project requireLaunchFromRunConsole(UUID projectId, User user);
    boolean isPlatformOperator(User user);
}
