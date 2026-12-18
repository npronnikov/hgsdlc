package ru.hgd.sdlc.application.authz;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.RunListCounts;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.project.ProjectAuthorization;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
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
public class AuthorizationService implements RunAccess {
    private final ProjectQueries projectRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionGateInstanceRepository gateRepository;
    private final ExecutionRunScheduleRepository scheduleRepository;
    private final TeamIdentityQueries teamRepository;
    private final ProjectAccess projectAccess;

    public AuthorizationService(ProjectQueries projectRepository, ExecutionRunRepository runRepository,
            ExecutionAuditEventRepository auditEventRepository, ExecutionGateInstanceRepository gateRepository,
            ExecutionRunScheduleRepository scheduleRepository, TeamIdentityQueries teamRepository) {
        this.projectRepository = projectRepository;
        this.runRepository = runRepository;
        this.auditEventRepository = auditEventRepository;
        this.gateRepository = gateRepository;
        this.scheduleRepository = scheduleRepository;
        this.teamRepository = teamRepository;
        this.projectAccess = new ProjectAuthorization(projectRepository, teamRepository);
    }

    @Override
    public void requireUsersManage(User user) {
        IdentityAuthorization.requireUsersManage(user);
    }

    public void requirePlatformOperator(User user, String message) {
        IdentityAuthorization.requirePlatformOperator(user, message);
    }

    @Override
    public void requireSettingsView(User user) {
        IdentityAuthorization.requireSettingsView(user);
    }

    public void requireSettingsEdit(User user) {
        IdentityAuthorization.requireSettingsEdit(user);
    }

    public void requireMcpSettingsEdit(User user) {
        IdentityAuthorization.requireMcpSettingsEdit(user);
    }

    /** Логи приложения: в хвосте могут быть пути/секреты окружения — только операторы платформы. */
    public void requireLogsView(User user) {
        IdentityAuthorization.requireLogsView(user);
    }

    public void requireCatalogEdit(User user) {
        IdentityAuthorization.requireCatalogEdit(user);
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
        IdentityAuthorization.requireCatalogView(user);
    }

    public void requireCatalogPublish(User user) {
        IdentityAuthorization.requireCatalogPublish(user);
    }

    public void requirePublicationAccess(User user) {
        IdentityAuthorization.requirePublicationAccess(user);
    }

    @Override
    public List<Project> listAccessibleProjects(User user) {
        return projectAccess.listAccessibleProjects(user);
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
        return projectAccess.resolveProjectTeamIdForCreate(user, requestedTeamId);
    }

    @Override
    public Project requireProjectView(UUID projectId, User user) {
        return projectAccess.requireProjectView(projectId, user);
    }

    public Project requireProjectEdit(UUID projectId, User user) {
        return projectAccess.requireProjectEdit(projectId, user);
    }

    public Project requireProjectExternalGateManage(UUID projectId, User user) {
        return projectAccess.requireProjectExternalGateManage(projectId, user);
    }

    public Project requireProjectMcpManage(UUID projectId, User user) {
        return projectAccess.requireProjectMcpManage(projectId, user);
    }

    public Project requireProjectWebhookManage(UUID projectId, User user) {
        return projectAccess.requireProjectWebhookManage(projectId, user);
    }

    public Project requireProjectRulesEdit(UUID projectId, User user) {
        return projectAccess.requireProjectRulesEdit(projectId, user);
    }

    public Project requireProjectPublicationTemplateEdit(UUID projectId, User user) {
        return projectAccess.requireProjectPublicationTemplateEdit(projectId, user);
    }

    public Project requireProjectArchive(UUID projectId, User user) {
        return projectAccess.requireProjectArchive(projectId, user);
    }

    public Project requireLaunchFromProductUi(UUID projectId, User user) {
        return projectAccess.requireLaunchFromProductUi(projectId, user);
    }

    public Project requireLaunchFromRunConsole(UUID projectId, User user) {
        return projectAccess.requireLaunchFromRunConsole(projectId, user);
    }

    @Override
    public RunEntity requireRunView(UUID runId, User user) {
        return requireScopedRun(runId, user);
    }

    public RunEntity requireRunOperate(UUID runId, User user) {
        RunEntity run = requireScopedRun(runId, user);
        if (!canUseRunConsole(user)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot operate runs from run console");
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
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    public RunScheduleEntity requireScheduleOperate(UUID scheduleId, User user) {
        requireAuthenticated(user, "Authentication is required to work with schedules");
        if (isPlatformOperator(user)) {
            return scheduleRepository.findById(scheduleId)
                    .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
        }
        RunScheduleEntity schedule = scheduleRepository.findByIdAndProjectTeamId(scheduleId, requireTeamId(user))
                .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
        if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
            throw new ForbiddenException("PRODUCT_OWNER cannot manage run schedules");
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

    public List<RunView> listAccessibleRunViews(User user, RunListFilter filter, int page, int size) {
        return listAccessibleRuns(user, filter, page, size).stream().map(RuntimeViewMapper::run).toList();
    }

    public List<RunView> listAccessibleRunViewsByProject(UUID projectId, User user, int limit) {
        return listAccessibleRunsByProject(projectId, user, limit).stream().map(RuntimeViewMapper::run).toList();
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
        return IdentityAuthorization.isPlatformOperator(user);
    }

    @Override
    public boolean canViewAnalytics(User user) {
        return IdentityAuthorization.canViewAnalytics(user);
    }

    /** Гейт для среза лога в воркспейс ассистента: только операторы платформы. */
    public boolean canViewAppLogs(User user) {
        return IdentityAuthorization.canViewAppLogs(user);
    }

    public Map<String, Boolean> permissions(User user) {
        return IdentityAuthorization.permissions(user);
    }

    private boolean canUseRunConsole(User user) {
        return IdentityAuthorization.canUseRunConsole(user);
    }

    public UUID requireTeamId(User user) {
        return IdentityAuthorization.requireTeamId(user);
    }

    public void requireAuthenticated(User user, String message) {
        IdentityAuthorization.requireAuthenticated(user, message);
    }

    private RunEntity requireScopedRun(UUID runId, User user) {
        requireAuthenticated(user, "Authentication is required to access runs");
        if (isPlatformOperator(user)) {
            return runRepository.findById(runId)
                    .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        }
        return runRepository.findByIdAndProjectTeamId(runId, requireTeamId(user))
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    public record ProjectTeamRef(UUID teamId, String teamName) {
        public static ProjectTeamRef empty() {
            return new ProjectTeamRef(null, null);
        }
    }
}
