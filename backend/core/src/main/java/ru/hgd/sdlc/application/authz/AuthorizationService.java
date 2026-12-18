package ru.hgd.sdlc.application.authz;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.RunListCounts;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.team.Team;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service("authorizationService")
@RequiredArgsConstructor
public class AuthorizationService implements AuthorizeUseCase {
    /** Роли, которых не хватило, — в отказе доступа одним перечнем через запятую. */
    public static final String PLATFORM_OPERATORS = "ADMIN, FLOW_CONFIGURATOR";
    /** Оператор платформы или участник команды: роли, которым открыто то, что закрыто владельцу продукта. */
    public static final String OPERATOR_OR_TEAM_MEMBER =
            PLATFORM_OPERATORS + ", " + names(RoleAssignments.TEAM_MEMBER_ROLES);
    /** Любая командная роль: достаточно быть отнесённым к команде. */
    public static final String ANY_TEAM_ROLE = names(List.of(TeamRole.values()));
    /** Все роли продукта, кроме аудитора: его доступ ограничен журналом действий. */
    public static final String ANY_ROLE_BUT_AUDITOR = PLATFORM_OPERATORS + ", " + ANY_TEAM_ROLE;

    private final ProjectRepository projectRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionGateInstanceRepository gateRepository;
    private final ExecutionRunScheduleRepository scheduleRepository;
    private final TeamRepository teamRepository;

    @Override
    public void requireUsersManage(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "User management requires admin access");
    }

    public void requirePlatformOperator(User user, String message) {
        if (!isPlatformOperator(user)) {
            throw new ForbiddenException(message, PLATFORM_OPERATORS);
        }
    }

    @Override
    public void requireSettingsView(User user) {
        requireAuthenticated(user, "Authentication is required to view settings");
    }

    public void requireSettingsEdit(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can edit settings");
    }

    public void requireMcpSettingsEdit(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "MCP settings require admin access");
    }

    /** Логи приложения: в хвосте могут быть пути/секреты окружения — только операторы платформы. */
    public void requireLogsView(User user) {
        requirePlatformOperator(user, "Application logs require platform operator access");
    }

    public void requireCatalogEdit(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can edit catalog");
    }

    /**
     * View gate for catalog entities (flow/skill/subagent) inlined into the
     * assistant prompt. The catalog is global-read (the REST list endpoints
     * return it to every authenticated user, with no per-team filter), so this
     * is an authentication-only gate — it MUST still run before any per-entity
     * fetch so an anonymous principal can never reach the use-cases.
     */
    @Override
    public void requireCatalogView(User user) {
        requireAuthenticated(user, "Authentication is required to view catalog");
    }

    public void requireCatalogPublish(User user) {
        requirePlatformOperator(user, "Only ADMIN and FLOW_CONFIGURATOR can publish catalog");
    }

    public void requirePublicationAccess(User user) {
        requirePlatformOperator(user, "Publication queue is available only to platform operators");
    }

    @Override
    public List<Project> listAccessibleProjects(User user) {
        requireAuthenticated(user, "Authentication is required to view projects");
        if (isPlatformOperator(user)) {
            return projectRepository.findAllByOrderByUpdatedAtDesc();
        }
        return projectRepository.findByTeamIdOrderByUpdatedAtDesc(requireTeamId(user));
    }

    public List<Team> listAccessibleTeams(User user) {
        requireAuthenticated(user, "Authentication is required to view teams");
        if (isPlatformOperator(user)) {
            return teamRepository.findAllByOrderByNameAsc();
        }
        UUID teamId = requireTeamId(user);
        Team team = teamRepository.findById(teamId)
                .orElseThrow(() -> new NotFoundException("Team not found: " + teamId));
        return List.of(team);
    }

    public ProjectTeamRef resolveProjectTeamRef(UUID projectId) {
        if (projectId == null) {
            return ProjectTeamRef.empty();
        }
        Project project = projectRepository.findById(projectId).orElse(null);
        if (project == null || project.getTeamId() == null) {
            return ProjectTeamRef.empty();
        }
        Team team = teamRepository.findById(project.getTeamId()).orElse(null);
        return new ProjectTeamRef(project.getTeamId(), team == null ? null : team.getName());
    }

    public Map<UUID, ProjectTeamRef> resolveProjectTeamRefs(Collection<UUID> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> resolvedProjectIds = projectIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (resolvedProjectIds.isEmpty()) {
            return Map.of();
        }

        Map<UUID, Project> projectsById = projectRepository.findAllById(resolvedProjectIds).stream()
                .collect(LinkedHashMap::new, (acc, project) -> acc.put(project.getId(), project), Map::putAll);
        List<UUID> teamIds = projectsById.values().stream()
                .map(Project::getTeamId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, Team> teamsById = teamIds.isEmpty()
                ? Map.of()
                : teamRepository.findAllById(teamIds).stream()
                        .collect(LinkedHashMap::new, (acc, team) -> acc.put(team.getId(), team), Map::putAll);

        Map<UUID, ProjectTeamRef> refsByProjectId = new LinkedHashMap<>();
        for (UUID projectId : resolvedProjectIds) {
            Project project = projectsById.get(projectId);
            if (project == null || project.getTeamId() == null) {
                refsByProjectId.put(projectId, ProjectTeamRef.empty());
                continue;
            }
            Team team = teamsById.get(project.getTeamId());
            refsByProjectId.put(projectId, new ProjectTeamRef(project.getTeamId(), team == null ? null : team.getName()));
        }
        return refsByProjectId;
    }

    public UUID resolveProjectTeamIdForCreate(User user, UUID requestedTeamId) {
        requireAuthenticated(user, "Authentication is required to create projects");
        if (user.hasGlobalRole(GlobalRole.ADMIN) || user.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR)) {
            UUID teamId = requestedTeamId != null ? requestedTeamId : getDefaultTeam().getId();
            ensureTeamExists(teamId);
            return teamId;
        }
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            UUID teamId = requireTeamId(user);
            if (requestedTeamId != null && !requestedTeamId.equals(teamId)) {
                throw new ForbiddenException("PRODUCT_OWNER can create projects only in own team", PLATFORM_OPERATORS);
            }
            return teamId;
        }
        if (hasTeamMemberCapabilities(user)) {
            UUID teamId = requireTeamId(user);
            if (requestedTeamId != null && !requestedTeamId.equals(teamId)) {
                throw new ForbiddenException("TEAM_MEMBER can create projects only in own team", PLATFORM_OPERATORS);
            }
            return teamId;
        }
        throw new ForbiddenException("Actor is not allowed to create projects", ANY_ROLE_BUT_AUDITOR);
    }

    @Override
    public Project requireProjectView(UUID projectId, User user) {
        return requireScopedProject(projectId, user, false, "Project not found: " + projectId);
    }

    public Project requireProjectEdit(UUID projectId, User user) {
        return requireScopedProject(projectId, user, false, "Project not found: " + projectId);
    }

    public Project requireProjectExternalGateManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage external gates", OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectMcpManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage project MCP servers", OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectWebhookManage(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage project webhooks", OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectRulesEdit(UUID projectId, User user) {
        Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot edit project rules", OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    public Project requireProjectPublicationTemplateEdit(UUID projectId, User user) {
        Project project = requireProjectEdit(projectId, user);
        if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot edit project publication templates", OPERATOR_OR_TEAM_MEMBER);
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
                    PLATFORM_OPERATORS + ", PRODUCT_OWNER");
        }
        return project;
    }

    public Project requireLaunchFromRunConsole(UUID projectId, User user) {
        Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
        if (!canUseRunConsole(user)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot launch from run console", OPERATOR_OR_TEAM_MEMBER);
        }
        return project;
    }

    @Override
    public RunEntity requireRunView(UUID runId, User user) {
        return requireScopedRun(runId, user);
    }

    public RunEntity requireRunOperate(UUID runId, User user) {
        RunEntity run = requireScopedRun(runId, user);
        if (!canUseRunConsole(user)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot operate runs from run console",
                    OPERATOR_OR_TEAM_MEMBER);
        }
        return run;
    }

    public GateInstanceEntity requireGateRespond(UUID gateId, User user) {
        requireAuthenticated(user, "Authentication is required to work with gates");
        if (isPlatformOperator(user)) {
            return gateRepository.findById(gateId)
                    .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        }
        return gateRepository.findByIdAndProjectTeamId(gateId, requireTeamId(user))
                .orElseThrow(() -> foreignDenied(gateRepository.findById(gateId).isPresent(), "Gate not found: " + gateId));
    }

    public RunScheduleEntity requireScheduleOperate(UUID scheduleId, User user) {
        requireAuthenticated(user, "Authentication is required to work with schedules");
        if (isPlatformOperator(user)) {
            return scheduleRepository.findById(scheduleId)
                    .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
        }
        RunScheduleEntity schedule = scheduleRepository.findByIdAndProjectTeamId(scheduleId, requireTeamId(user))
                .orElseThrow(() -> foreignDenied(scheduleRepository.existsById(scheduleId),
                        "Run schedule not found: " + scheduleId));
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            // операторы платформы уже прошли выше: остаётся роль участника команды
            throw new ForbiddenException("PRODUCT_OWNER cannot manage run schedules",
                    names(RoleAssignments.TEAM_MEMBER_ROLES));
        }
        return schedule;
    }

    public List<RunEntity> listAccessibleRuns(User user, int limit) {
        requireAuthenticated(user, "Authentication is required to view runs");
        int effectiveLimit = limit <= 0 ? 20 : limit;
        if (isPlatformOperator(user)) {
            return runRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, effectiveLimit));
        }
        return runRepository.findByProjectTeamIdOrderByCreatedAtDesc(requireTeamId(user), PageRequest.of(0, effectiveLimit));
    }

    public List<RunEntity> listAccessibleRuns(User user, RunListFilter filter, int page, int size) {
        requireAuthenticated(user, "Authentication is required to view runs");
        return runRepository.findRuns(withTeamScope(user, filter), page, size);
    }

    public RunListCounts accessibleRunCounts(User user, RunListFilter filter) {
        requireAuthenticated(user, "Authentication is required to view runs");
        return runRepository.countRuns(withTeamScope(user, filter));
    }

    public List<String> listAccessibleRunCreators(User user, Boolean debugMode) {
        requireAuthenticated(user, "Authentication is required to view runs");
        return runRepository.findDistinctRunCreators(
                isPlatformOperator(user) ? null : requireTeamId(user), debugMode);
    }

    private RunListFilter withTeamScope(User user, RunListFilter filter) {
        if (isPlatformOperator(user)) {
            return filter;
        }
        return new RunListFilter(
                requireTeamId(user), filter.projectId(), filter.createdBy(), filter.statuses(),
                filter.searchText(), filter.debugMode());
    }

    public List<RunEntity> listAccessibleRunsByProject(UUID projectId, User user, int limit) {
        requireProjectView(projectId, user);
        PageRequest pageRequest = PageRequest.of(0, limit <= 0 ? 10 : limit);
        if (isPlatformOperator(user)) {
            return runRepository.findByProjectIdOrderByCreatedAtDesc(projectId, pageRequest);
        }
        return runRepository.findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(projectId, requireTeamId(user), pageRequest);
    }

    public List<RunEntity> listAccessibleDebugRuns(User user, String canonicalName, int limit) {
        requireAuthenticated(user, "Authentication is required to view debug runs");
        int effectiveLimit = Math.min(Math.max(limit, 1), 200);
        PageRequest pageRequest = PageRequest.of(0, effectiveLimit);
        if (isPlatformOperator(user)) {
            return runRepository.findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(canonicalName, true, pageRequest);
        }
        return runRepository.findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
                canonicalName,
                true,
                requireTeamId(user),
                pageRequest
        );
    }

    public long countAccessibleRunsByStatuses(User user, Collection<RunStatus> statuses) {
        requireAuthenticated(user, "Authentication is required to view run metrics");
        if (isPlatformOperator(user)) {
            return runRepository.countByStatusIn(statuses);
        }
        return runRepository.countByStatusInAndProjectTeamId(statuses, requireTeamId(user));
    }

    public long countAccessibleRunsByStatusesSince(User user, Collection<RunStatus> statuses, Instant createdAt) {
        requireAuthenticated(user, "Authentication is required to view run metrics");
        if (isPlatformOperator(user)) {
            return runRepository.countByStatusInAndCreatedAtGreaterThanEqual(statuses, createdAt);
        }
        return runRepository.countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(
                statuses,
                createdAt,
                requireTeamId(user)
        );
    }

    public long countAccessibleAuditEventsSince(User user, Instant eventTime) {
        requireAuthenticated(user, "Authentication is required to view audit metrics");
        if (isPlatformOperator(user)) {
            return auditEventRepository.countByEventTimeGreaterThanEqual(eventTime);
        }
        return auditEventRepository.countByEventTimeGreaterThanEqualAndProjectTeamId(eventTime, requireTeamId(user));
    }

    public List<GateInstanceEntity> listAccessibleOpenGates(User user, Collection<GateStatus> statuses) {
        requireAuthenticated(user, "Authentication is required to view gate inbox");
        if (isPlatformOperator(user)) {
            return gateRepository.findByStatusInOrderByOpenedAtAsc(statuses);
        }
        return gateRepository.findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(statuses, requireTeamId(user));
    }

    @Override
    public List<RunScheduleEntity> listAccessibleSchedules(User user, UUID projectId) {
        requireAuthenticated(user, "Authentication is required to view schedules");
        if (projectId != null) {
            requireProjectView(projectId, user);
        }
        if (isPlatformOperator(user)) {
            return projectId == null
                    ? scheduleRepository.findAllByOrderByCreatedAtDesc()
                    : scheduleRepository.findByProjectIdOrderByCreatedAtDesc(projectId);
        }
        UUID teamId = requireTeamId(user);
        if (projectId != null) {
            return scheduleRepository.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                    .filter(schedule -> projectId.equals(schedule.getProjectId()))
                    .toList();
        }
        return scheduleRepository.findByProjectTeamIdOrderByCreatedAtDesc(teamId);
    }

    public Team getDefaultTeam() {
        return teamRepository.findDefaultTeam()
                .orElseThrow(() -> new NotFoundException("Default team not found"));
    }

    @Override
    public boolean isPlatformOperator(User user) {
        return isActive(user) && (user.hasGlobalRole(GlobalRole.ADMIN) || user.hasGlobalRole(GlobalRole.FLOW_CONFIGURATOR));
    }

    @Override
    public boolean canViewAnalytics(User user) {
        return isActive(user) && (isPlatformOperator(user) || user.isTeamUser());
    }

    /** Гейт для среза лога в воркспейс ассистента: только операторы платформы. */
    public boolean canViewAppLogs(User user) {
        return isPlatformOperator(user);
    }

    public Map<String, Boolean> permissions(User user) {
        boolean active = isActive(user);
        boolean operator = isPlatformOperator(user);
        boolean admin = active && user.hasGlobalRole(GlobalRole.ADMIN);
        boolean auditor = isAuditor(user);
        boolean scoped = operator || (active && user.isTeamUser() && user.getTeamId() != null);
        Map<String, Boolean> result = new LinkedHashMap<>();
        // Каталог глобально читаем любым активным пользователем, кроме аудитора:
        // его доступ к платформе ограничен журналом действий
        result.put("catalog_view", active && !auditor);
        result.put("catalog_edit", operator);
        result.put("publication_view", operator);
        result.put("settings_edit", operator);
        result.put("mcp_settings_edit", admin);
        result.put("users_manage", admin);
        result.put("product_launch", canUseProductLaunch(user));
        result.put("run_console", canUseRunConsole(user));
        result.put("run_list", scoped);
        result.put("benchmark", operator);
        result.put("project_create", scoped);
        result.put("project_settings_edit", scoped && !user.hasTeamRole(TeamRole.PRODUCT_OWNER));
        result.put("project_team_assign", operator);
        result.put("cross_team_view", operator);
        result.put("flow_debug", operator);
        result.put("user_activity_view", admin || auditor);
        return Map.copyOf(result);
    }

    /** Аудитор: глобальная роль с доступом только к журналу действий пользователей. */
    public boolean isAuditor(User user) {
        return isActive(user) && user.hasGlobalRole(GlobalRole.AUDITOR);
    }

    /** Журнал действий доступен только администратору и аудитору, остальным он закрыт. */
    public boolean canViewUserActivity(User user) {
        return isActive(user) && (user.hasGlobalRole(GlobalRole.ADMIN) || user.hasGlobalRole(GlobalRole.AUDITOR));
    }

    /** Переключатели и сроки хранения журнала меняет только администратор. */
    public void requireUserActivitySettingsManage(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "User activity settings require admin access");
    }

    /** Целостность журнала проверяет только администратор: аудитор журнал читает, но не сверяет. */
    public void requireUserActivityIntegrityCheck(User user) {
        requireGlobalRole(user, GlobalRole.ADMIN, "User activity integrity check requires admin access");
    }

    private boolean canUseProductLaunch(User user) {
        return isPlatformOperator(user) || (isActive(user) && user.getTeamId() != null
                && user.hasTeamRole(TeamRole.PRODUCT_OWNER));
    }

    private boolean canUseRunConsole(User user) {
        return isPlatformOperator(user) || (isActive(user) && user.getTeamId() != null
                && hasTeamMemberCapabilities(user));
    }

    private boolean isActive(User user) {
        return user != null && user.isEnabled();
    }

    public UUID requireTeamId(User user) {
        requireAuthenticated(user, "Authentication is required");
        if (!user.isTeamUser() || user.getTeamId() == null) {
            throw new ForbiddenException("Actor is not assigned to a team", ANY_TEAM_ROLE);
        }
        return user.getTeamId();
    }

    public void requireAuthenticated(User user, String message) {
        if (!isActive(user)) {
            throw new ForbiddenException(message);
        }
    }

    private void requireGlobalRole(User user, GlobalRole role, String message) {
        if (!isActive(user) || !user.hasGlobalRole(role)) {
            throw new ForbiddenException(message, role.name());
        }
    }

    private Project requireScopedProject(UUID projectId, User user, boolean allowOnlyView, String notFoundMessage) {
        requireAuthenticated(user, "Authentication is required to access projects");
        if (isPlatformOperator(user)) {
            return projectRepository.findById(projectId)
                    .orElseThrow(() -> new NotFoundException(notFoundMessage));
        }
        return projectRepository.findByIdAndTeamId(projectId, requireTeamId(user))
                .orElseThrow(() -> foreignDenied(projectRepository.findById(projectId).isPresent(), notFoundMessage));
    }

    private RunEntity requireScopedRun(UUID runId, User user) {
        requireAuthenticated(user, "Authentication is required to access runs");
        if (isPlatformOperator(user)) {
            return runRepository.findById(runId)
                    .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        }
        return runRepository.findByIdAndProjectTeamId(runId, requireTeamId(user))
                .orElseThrow(() -> foreignDenied(runRepository.findById(runId).isPresent(), "Run not found: " + runId));
    }

    /** Объект есть, но не в команде актёра: ответ тот же, а журнал узнаёт об отказе. */
    private static NotFoundException foreignDenied(boolean exists, String notFoundMessage) {
        return exists ? new ForeignObjectDeniedException(notFoundMessage) : new NotFoundException(notFoundMessage);
    }

    private boolean hasTeamMemberCapabilities(User user) {
        return user != null && user.getTeamRole() != null
                && ru.hgd.sdlc.domain.auth.RoleAssignments.TEAM_MEMBER_ROLES.contains(user.getTeamRole());
    }

    private static String names(List<? extends Enum<?>> roles) {
        return roles.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(", "));
    }

    private void ensureTeamExists(UUID teamId) {
        if (teamRepository.findById(teamId).isEmpty()) {
            throw new NotFoundException("Team not found: " + teamId);
        }
    }

    public record ProjectTeamRef(UUID teamId, String teamName) {
        public static ProjectTeamRef empty() {
            return new ProjectTeamRef(null, null);
        }
    }
}
