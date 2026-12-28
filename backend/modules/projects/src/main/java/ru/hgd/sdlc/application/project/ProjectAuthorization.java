package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.UUID;

import static ru.hgd.sdlc.application.authz.IdentityAuthorization.requireAuthenticated;
import static ru.hgd.sdlc.application.authz.IdentityAuthorization.requireTeamId;
import static ru.hgd.sdlc.application.authz.IdentityAuthorization.canUseProductLaunch;
import static ru.hgd.sdlc.application.authz.IdentityAuthorization.canUseRunConsole;
import static ru.hgd.sdlc.application.authz.IdentityAuthorization.hasTeamMemberCapabilities;

@Service("projectAuthorization")
public class ProjectAuthorization implements ProjectAccess {
    private final ProjectQueries projectRepository;
    private final TeamIdentityQueries teamRepository;

    public ProjectAuthorization(ProjectQueries projects, TeamIdentityQueries teams) {
        projectRepository = projects;
        teamRepository = teams;
    }

    @Override public boolean isPlatformOperator(User user) {
        return IdentityAuthorization.isPlatformOperator(user);
    }

    public List<Project> listAccessibleProjects(User user) {
        requireAuthenticated(user, "Authentication is required to view projects");
        if (isPlatformOperator(user)) {
            return projectRepository.findAllByOrderByUpdatedAtDesc();
        }
        return projectRepository.findByTeamIdOrderByUpdatedAtDesc(requireTeamId(user));
    }

    public UUID resolveProjectTeamIdForCreate(User user, UUID requestedTeamId) {
        requireAuthenticated(user, "Authentication is required to create projects");
        if (user.hasGlobalRole(GlobalRole.ADMIN) || user.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR)) {
            UUID teamId = requestedTeamId != null ? requestedTeamId : teamRepository.findDefaultTeam().orElseThrow(() -> new NotFoundException("Default team not found")).getId();
            ensureTeamExists(teamId);
            return teamId;
        }
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            UUID teamId = requireTeamId(user);
            if (requestedTeamId != null && !requestedTeamId.equals(teamId)) {
                throw new ForbiddenException("PRODUCT_OWNER can create projects only in own team",
                        IdentityAuthorization.PLATFORM_OPERATORS);
            }
            return teamId;
        }
        if (hasTeamMemberCapabilities(user)) {
            UUID teamId = requireTeamId(user);
            if (requestedTeamId != null && !requestedTeamId.equals(teamId)) {
                throw new ForbiddenException("TEAM_MEMBER can create projects only in own team",
                        IdentityAuthorization.PLATFORM_OPERATORS);
            }
            return teamId;
        }
        throw new ForbiddenException("Actor is not allowed to create projects", IdentityAuthorization.ANY_ROLE_BUT_AUDITOR);
    }

    public Project requireProjectView(UUID projectId, User user) {
        return requireScopedProject(projectId, user, false, "Project not found: " + projectId);
    }

    public Project requireProjectEdit(UUID projectId, User user) {
        return requireScopedProject(projectId, user, false, "Project not found: " + projectId);
    }

    public Project requireProjectExternalGateManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage external gates", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectMcpManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage project MCP servers", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectWebhookManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage project webhooks", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectRulesEdit(UUID projectId, User user) {
        Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot edit project rules", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectPublicationTemplateEdit(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot edit project publication templates", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectArchive(UUID projectId, User user) {
        return requireProjectEdit(projectId, user);
    }

    public Project requireLaunchFromProductUi(UUID projectId, User user) {
        Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
        if (!canUseProductLaunch(user)) {
            throw new ForbiddenException("TEAM_MEMBER cannot launch from product UI",
                    IdentityAuthorization.PLATFORM_OPERATORS + ", PRODUCT_OWNER");
        }
        return project;
    }

    public Project requireLaunchFromRunConsole(UUID projectId, User user) {
        Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
        if (!canUseRunConsole(user)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot launch from run console", IdentityAuthorization.OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    private Project requireScopedProject(UUID projectId, User user, boolean allowOnlyView, String notFoundMessage) {
        requireAuthenticated(user, "Authentication is required to access projects");
        if (isPlatformOperator(user)) {
            return projectRepository.findById(projectId)
                    .orElseThrow(() -> new NotFoundException(notFoundMessage));
        }
        return projectRepository.findByIdAndTeamId(projectId, requireTeamId(user))
                // объект есть, но не в команде актёра: ответ тот же, а журнал узнаёт об отказе
                .orElseThrow(() -> foreignDenied(projectRepository.findById(projectId).isPresent(), notFoundMessage));
    }

    private static NotFoundException foreignDenied(boolean exists, String notFoundMessage) {
        return exists ? new ForeignObjectDeniedException(notFoundMessage) : new NotFoundException(notFoundMessage);
    }

    private void ensureTeamExists(UUID teamId) {
        if (teamRepository.findById(teamId).isEmpty()) {
            throw new NotFoundException("Team not found: " + teamId);
        }
    }
}
