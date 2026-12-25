package ru.hgd.sdlc.application.authz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.ProjectAuthorization;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.team.Team;

@ExtendWith(MockitoExtension.class)
class AuthorizationServiceTest {
    @Mock
    private ProjectQueries projectRepository;
    @Mock
    private ExecutionRunRepository runRepository;
    @Mock
    private ExecutionAuditEventRepository auditEventRepository;
    @Mock
    private ExecutionGateInstanceRepository gateRepository;
    @Mock
    private ExecutionRunScheduleRepository scheduleRepository;
    @Mock
    private TeamIdentityQueries teamRepository;

    private AuthorizationService service() {
        return new AuthorizationService(projectRepository, runRepository, auditEventRepository,
                gateRepository, scheduleRepository, teamRepository, projectPolicy(), org.mockito.Mockito.mock(ru.hgd.sdlc.application.authz.GateVisibility.class));
    }

    private ProjectAuthorization projectPolicy() {
        return new ProjectAuthorization(projectRepository, teamRepository);
    }

    @Test
    void absentAndInactiveActorsHaveNoCapabilitiesAndCannotUseGuards() {
        var authorization = service();
        for (User actor : java.util.Arrays.asList(null,
                User.builder().globalRole(GlobalRole.ADMIN).enabled(false).build())) {
            assertTrue(authorization.permissions(actor).values().stream().noneMatch(Boolean.TRUE::equals));
            assertThrows(ForbiddenException.class, () -> authorization.requireCatalogView(actor));
            assertThrows(ForbiddenException.class, () -> authorization.requirePlatformOperator(actor, "operator"));
            assertThrows(ForbiddenException.class, () -> projectPolicy().requireProjectView(UUID.randomUUID(), actor));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PRODUCT_OWNER", "TEAM_MEMBER", "DEV", "QA", "SA"})
    void teamCapabilitiesStayScopedAndDoNotGrantOperatorAccess(String role) {
        TeamRole teamRole = TeamRole.valueOf(role);
        UUID teamId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID scheduleId = UUID.randomUUID();
        User actor = User.builder().teamRole(teamRole).teamId(teamId).enabled(true).build();
        Project project = Project.builder().id(projectId).teamId(teamId).build();
        RunEntity run = RunEntity.builder().id(runId).projectId(projectId).build();
        RunScheduleEntity schedule = RunScheduleEntity.builder().id(scheduleId).projectId(projectId).build();
        when(projectRepository.findByIdAndTeamId(projectId, teamId)).thenReturn(Optional.of(project));
        when(runRepository.findByIdAndProjectTeamId(runId, teamId)).thenReturn(Optional.of(run));
        when(scheduleRepository.findByIdAndProjectTeamId(scheduleId, teamId)).thenReturn(Optional.of(schedule));
        AuthorizationService service = service();
        ProjectAuthorization projectPolicy = projectPolicy();
        var permissions = service.permissions(actor);
        assertTrue(permissions.get("catalog_view"));
        assertFalse(permissions.get("catalog_edit"));
        assertFalse(permissions.get("users_manage"));
        assertEquals(teamRole == TeamRole.PRODUCT_OWNER, permissions.get("product_launch"));
        assertEquals(teamRole != TeamRole.PRODUCT_OWNER, permissions.get("run_console"));
        assertEquals(teamRole != TeamRole.PRODUCT_OWNER, permissions.get("project_settings_edit"));
        assertEquals(teamId, projectPolicy.resolveProjectTeamIdForCreate(actor, teamId));
        assertEquals(project, projectPolicy.requireProjectView(projectId, actor));
        assertEquals(run, service.requireRunView(runId, actor));
        assertDoesNotThrow(() -> service.requireCatalogView(actor));
        if (teamRole == TeamRole.PRODUCT_OWNER) {
            assertEquals(project, projectPolicy.requireLaunchFromProductUi(projectId, actor));
            assertThrows(ForbiddenException.class, () -> projectPolicy.requireLaunchFromRunConsole(projectId, actor));
            assertThrows(ForbiddenException.class, () -> service.requireScheduleOperate(scheduleId, actor));
            assertThrows(ForbiddenException.class, () -> projectPolicy.requireProjectRulesEdit(projectId, actor));
            assertThrows(ForbiddenException.class, () -> service.requireRunOperate(runId, actor));
        } else {
            assertThrows(ForbiddenException.class, () -> projectPolicy.requireLaunchFromProductUi(projectId, actor));
            assertEquals(project, projectPolicy.requireLaunchFromRunConsole(projectId, actor));
            assertEquals(project, projectPolicy.requireProjectRulesEdit(projectId, actor));
            assertEquals(project, projectPolicy.requireProjectPublicationTemplateEdit(projectId, actor));
            assertEquals(run, service.requireRunOperate(runId, actor));
            assertEquals(schedule, service.requireScheduleOperate(scheduleId, actor));
        }
        assertThrows(ForbiddenException.class, () -> service.requireUsersManage(actor));
        assertThrows(ForbiddenException.class, () -> service.requireCatalogEdit(actor));
        assertThrows(ForbiddenException.class, () -> service.requirePlatformOperator(actor, "benchmark"));
        assertThrows(ForbiddenException.class, () -> projectPolicy.resolveProjectTeamIdForCreate(actor, UUID.randomUUID()));
        assertThrows(NotFoundException.class, () -> projectPolicy.requireProjectView(UUID.randomUUID(), actor));
        assertThrows(NotFoundException.class, () -> service.requireRunView(UUID.randomUUID(), actor));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "FLOW_CONFIGURATOR"})
    void globalOperatorsKeepExistingCrossTeamCapabilities(String role) {
        User actor = User.builder().globalRole(GlobalRole.valueOf(role)).enabled(true).build();
        UUID projectId = UUID.randomUUID();
        Project project = Project.builder().id(projectId).teamId(UUID.randomUUID()).build();
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        AuthorizationService service = service();
        ProjectAuthorization projectPolicy = projectPolicy();
        assertEquals(project, projectPolicy.requireLaunchFromProductUi(projectId, actor));
        assertEquals(project, projectPolicy.requireLaunchFromRunConsole(projectId, actor));
        assertEquals(project, projectPolicy.requireProjectExternalGateManage(projectId, actor));
        assertDoesNotThrow(() -> service.requireCatalogEdit(actor));
        assertDoesNotThrow(() -> service.requirePlatformOperator(actor, "benchmark"));
        if ("ADMIN".equals(role)) assertDoesNotThrow(() -> service.requireUsersManage(actor));
        else assertThrows(ForbiddenException.class, () -> service.requireUsersManage(actor));
    }

    @Test
    void resolveProjectTeamRefsBatchesProjectsAndTeams() {
        AuthorizationService service = new AuthorizationService(
                projectRepository,
                runRepository,
                auditEventRepository,
                gateRepository,
                scheduleRepository,
                teamRepository,
                projectPolicy(), org.mockito.Mockito.mock(ru.hgd.sdlc.application.authz.GateVisibility.class)
        );
        UUID projectIdOne = UUID.randomUUID();
        UUID projectIdTwo = UUID.randomUUID();
        UUID teamIdOne = UUID.randomUUID();
        UUID teamIdTwo = UUID.randomUUID();

        Project projectOne = Project.builder().id(projectIdOne).teamId(teamIdOne).build();
        Project projectTwo = Project.builder().id(projectIdTwo).teamId(teamIdTwo).build();
        Team teamOne = Team.builder().id(teamIdOne).name("Core").build();
        Team teamTwo = Team.builder().id(teamIdTwo).name("Ops").build();

        when(projectRepository.findAllById(List.of(projectIdOne, projectIdTwo)))
                .thenReturn(List.of(projectOne, projectTwo));
        when(teamRepository.findAllById(List.of(teamIdOne, teamIdTwo)))
                .thenReturn(List.of(teamOne, teamTwo));

        Map<UUID, AuthorizationService.ProjectTeamRef> result = service.resolveProjectTeamRefs(Arrays.asList(
                projectIdOne,
                projectIdTwo,
                projectIdOne,
                null
        ));

        assertEquals(new AuthorizationService.ProjectTeamRef(teamIdOne, "Core"), result.get(projectIdOne));
        assertEquals(new AuthorizationService.ProjectTeamRef(teamIdTwo, "Ops"), result.get(projectIdTwo));
        verify(projectRepository).findAllById(List.of(projectIdOne, projectIdTwo));
        verify(teamRepository).findAllById(List.of(teamIdOne, teamIdTwo));
        verifyNoMoreInteractions(projectRepository, teamRepository);
    }
}
