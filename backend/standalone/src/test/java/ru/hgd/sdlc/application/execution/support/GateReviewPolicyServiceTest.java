package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.team.*;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GateReviewPolicyServiceTest {
    @Mock ProjectRepository projects;
    @Mock ExecutionRunRepository runs;
    @Mock ExecutionAuditEventRepository audits;
    @Mock ExecutionGateInstanceRepository gates;
    @Mock ExecutionRunScheduleRepository schedules;
    @Mock TeamRepository teams;
    @Mock org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final UUID teamId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private RunEntity run;
    private Team team;
    private GateReviewPolicyService policy;

    @BeforeEach
    void setUp() {
        run = RunEntity.builder().id(runId).projectId(projectId).build();
        team = Team.builder().id(teamId).status(TeamStatus.ACTIVE).build();
        var authorization = new AuthorizationService(projects, runs, audits, gates, schedules, teams, mock(ProjectAccess.class), org.mockito.Mockito.mock(ru.hgd.sdlc.application.authz.GateVisibility.class));
        var benchmark = new ru.hgd.sdlc.application.benchmark.BenchGatePolicyService(jdbc);
        var executions = mock(ExecutionNodeExecutionRepository.class);
        var mapper = new ObjectMapper();
        policy = new GateReviewPolicyService(authorization,
                new GateAssigneePolicy(authorization, benchmark, projects, teams, mapper), runs, executions,
                benchmark, new GateDecisionPolicyService(mapper, executions),
                new HumanApprovalContract(new JsonPayloads(mapper)));
    }

    @Test
    void inputDiscussionUsesInputPolicyWithoutApprovalContextOrReviewerSlots() {
        var authorization = mock(ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase.class);
        var decisions = mock(GateDecisionPolicyService.class);
        var benchmark = mock(ru.hgd.sdlc.application.benchmark.BenchGatePolicyService.class);
        var contract = mock(HumanApprovalContract.class);
        var inputPolicy = new GateReviewPolicyService(authorization,
                new GateAssigneePolicy(authorization, benchmark, projects, teams, new ObjectMapper()), runs,
                mock(ExecutionNodeExecutionRepository.class), benchmark, decisions, contract);
        var gate = ru.hgd.sdlc.domain.execution.GateInstanceEntity.builder().id(UUID.randomUUID())
                .runId(runId).nodeId("input").gateKind(ru.hgd.sdlc.domain.execution.GateKind.HUMAN_INPUT)
                .status(ru.hgd.sdlc.domain.execution.GateStatus.FAILED_VALIDATION).build();
        var node = mock(ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.class);
        var actor = actor(TeamRole.QA);
        when(authorization.requireRunView(runId, actor)).thenReturn(run);
        when(decisions.requireNode(null, "input")).thenReturn(node);
        inputPolicy.requireDiscussionAction(gate, run, java.util.List.of(), actor);
        verify(authorization).requireGateRespond(gate.getId(), actor);
        verify(decisions).requireCurrentInput(run, gate, node);
        verify(decisions).enforceGateRole(node, actor);
        verify(decisions).validateSubmitInputGateState(gate, gate.getResourceVersion());
        verify(benchmark).enforceHumanInputAllowed(BenchmarkGateContext.fromRun(run), actor);
        verifyNoInteractions(contract);
    }

    @Test
    void historicalInputDiscussionReadChecksRoleWithoutCurrentGateOrWritePolicy() {
        var authorization = mock(ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase.class);
        var decisions = mock(GateDecisionPolicyService.class);
        var benchmark = mock(ru.hgd.sdlc.application.benchmark.BenchGatePolicyService.class);
        var inputPolicy = new GateReviewPolicyService(authorization,
                new GateAssigneePolicy(authorization, benchmark, projects, teams, new ObjectMapper()), runs,
                mock(ExecutionNodeExecutionRepository.class), benchmark, decisions, mock(HumanApprovalContract.class));
        var gate = ru.hgd.sdlc.domain.execution.GateInstanceEntity.builder().id(UUID.randomUUID())
                .runId(runId).nodeId("input").gateKind(ru.hgd.sdlc.domain.execution.GateKind.HUMAN_INPUT)
                .status(ru.hgd.sdlc.domain.execution.GateStatus.SUBMITTED).build();
        var node = mock(ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.class);
        var actor = actor(TeamRole.QA);
        when(authorization.requireRunView(runId, actor)).thenReturn(run);
        when(decisions.requireNode(null, "input")).thenReturn(node);
        when(decisions.normalizeNodeKind(node)).thenReturn("human_input");
        inputPolicy.requireDiscussionRead(gate, run, actor);
        verify(decisions).enforceGateReadRole(node, actor);
        verify(decisions, never()).requireCurrentInput(any(), any(), any());
        verify(authorization, never()).requireGateRespond(any(), any());
        verifyNoInteractions(benchmark);
    }

    private User actor(TeamRole role) {
        return User.builder().id(UUID.randomUUID()).username("reviewer").teamId(teamId).teamRole(role).enabled(true).build();
    }

    private void accessibleTeamRun() {
        when(runs.findByIdAndProjectTeamId(runId, teamId)).thenReturn(Optional.of(run));
    }

    private void activeProjectTeam() {
        when(projects.findById(projectId)).thenReturn(Optional.of(Project.builder().id(projectId).teamId(teamId).build()));
        when(teams.findById(teamId)).thenReturn(Optional.of(team));
    }

    @ParameterizedTest
    @EnumSource(TeamRole.class)
    void assigneeRequiresExactRole(TeamRole role) {
        accessibleTeamRun();
        activeProjectTeam();
        User user = actor(role);
        assertDoesNotThrow(() -> policy.requireAssignee(runId, role, user));
        TeamRole different = role == TeamRole.QA ? TeamRole.DEV : TeamRole.QA;
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, different, user));
    }

    @ParameterizedTest
    @EnumSource(value = TeamRole.class, names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void omittedAssigneeAllowsGeneralTeamRoles(TeamRole role) {
        accessibleTeamRun();
        activeProjectTeam();
        assertDoesNotThrow(() -> policy.requireAssignee(runId, null, actor(role)));
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, null, actor(TeamRole.PRODUCT_OWNER)));
    }

    @ParameterizedTest
    // Аудитор — глобальная роль, но не оператор платформы: в гейтах он не действует
    @EnumSource(value = GlobalRole.class, names = {"ADMIN", "FLOW_CONFIGURATOR"})
    void operatorMayActAsAssigneeButCannotOverrideReviewerRole(GlobalRole role) {
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        activeProjectTeam();
        User operator = User.builder().id(UUID.randomUUID()).globalRole(role).enabled(true).build();
        assertDoesNotThrow(() -> policy.requireAssignee(runId, TeamRole.QA, operator));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, null, operator));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, operator.getId(), operator));
    }

    @Test
    void auditorCannotActInGates() {
        // отказ следует до обращений к запускам и командам — заглушек не нужно
        User auditor = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.AUDITOR).enabled(true).build();
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, TeamRole.QA, auditor));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, auditor.getId(), auditor));
    }

    @Test
    void onlyExactRoleMayClaimFreeReviewerSlot() {
        accessibleTeamRun();
        activeProjectTeam();
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, null, actor(TeamRole.QA)));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, null, actor(TeamRole.DEV)));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.TEAM_MEMBER, null, actor(TeamRole.DEV)));
    }

    @Test
    void ownershipUsesUuidAndSurvivesRoleAndLoginChanges() {
        accessibleTeamRun();
        activeProjectTeam();
        User owner = actor(TeamRole.QA);
        UUID ownerId = owner.getId();
        owner.setUsername("renamed");
        owner.setTeamRole(TeamRole.DEV);
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, ownerId, owner));
        User otherQa = actor(TeamRole.QA);
        otherQa.setUsername(owner.getUsername());
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, ownerId, otherQa));
    }

    @Test
    void disabledActorCannotReadOrMutateEvenOwnedSlot() {
        User disabled = actor(TeamRole.QA);
        disabled.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> policy.requireReadAccess(runId, disabled));
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, TeamRole.QA, disabled));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, disabled.getId(), disabled));
    }

    @Test
    void transferredOwnerLosesRunAccessWithoutReleasingOwnership() {
        User owner = actor(TeamRole.QA);
        owner.setTeamId(UUID.randomUUID());
        assertThrows(NotFoundException.class, () -> policy.requireReviewer(runId, TeamRole.QA, owner.getId(), owner));
        assertThrows(NotFoundException.class, () -> policy.requireReadAccess(runId, owner));
        assertThrows(NotFoundException.class, () -> policy.requireAssignee(runId, TeamRole.QA, owner));
    }

    @Test
    void archivedTeamCanReadHistoryButCannotMutate() {
        accessibleTeamRun();
        activeProjectTeam();
        team.setStatus(TeamStatus.ARCHIVED);
        User user = actor(TeamRole.QA);
        assertEquals(run, policy.requireReadAccess(runId, user));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, user.getId(), user));
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, TeamRole.QA, user));
    }

    @Test
    void readDoesNotRequireAssigneeOrReviewerRole() {
        accessibleTeamRun();
        assertEquals(run, policy.requireReadAccess(runId, actor(TeamRole.DEV)));
    }

    @Test
    void autoBenchmarkKeepsReplayAccessButDeniesFreshAssigneeAndReviewerActions() {
        accessibleTeamRun();
        benchmarkMode("AUTOMATIC");
        var actor = actor(TeamRole.QA);
        assertEquals(run, policy.requireReadAccess(runId, actor));
        assertEquals(run, policy.requireMutationAccess(runId, actor));
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, TeamRole.QA, actor));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, null, actor));
    }

    @Test
    void manualBenchmarkDoesNotOverrideExactReviewerRoleOrUuidOwnership() {
        accessibleTeamRun(); activeProjectTeam();
        benchmarkMode("MANUAL");
        var qa = actor(TeamRole.QA);
        assertDoesNotThrow(() -> policy.requireMutationAccess(runId, qa));
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, null, qa));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.SA, null, qa));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, UUID.randomUUID(), qa));
        qa.setTeamRole(TeamRole.DEV);
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, qa.getId(), qa));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void benchmarkMode(String mode) {
        run.setLaunchSource(ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq(runId)))
                .thenReturn(java.util.List.of(mode));
    }

}
