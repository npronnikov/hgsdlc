package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.hgd.sdlc.application.authz.AuthorizationService;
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
    @Mock ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository benchmarks;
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
        policy = new GateReviewPolicyService(new AuthorizationService(projects, runs, audits, gates, schedules, teams), projects, teams, runs,
                mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class),
                new ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService(benchmarks),
                new GateDecisionPolicyService(new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)), new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));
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
    @EnumSource(GlobalRole.class)
    void operatorMayActAsAssigneeButCannotOverrideReviewerRole(GlobalRole role) {
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        activeProjectTeam();
        User operator = User.builder().id(UUID.randomUUID()).globalRole(role).enabled(true).build();
        assertDoesNotThrow(() -> policy.requireAssignee(runId, TeamRole.QA, operator));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, null, operator));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, operator.getId(), operator));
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
        benchmarkMode(ru.hgd.sdlc.domain.benchmark.BenchGatesMode.AUTO_APPROVE);
        var actor = actor(TeamRole.QA);
        assertEquals(run, policy.requireReadAccess(runId, actor));
        assertEquals(run, policy.requireMutationAccess(runId, actor));
        assertThrows(ForbiddenException.class, () -> policy.requireAssignee(runId, TeamRole.QA, actor));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, null, actor));
    }

    @Test
    void manualBenchmarkDoesNotOverrideExactReviewerRoleOrUuidOwnership() {
        accessibleTeamRun(); activeProjectTeam();
        benchmarkMode(ru.hgd.sdlc.domain.benchmark.BenchGatesMode.MANUAL);
        var qa = actor(TeamRole.QA);
        assertDoesNotThrow(() -> policy.requireMutationAccess(runId, qa));
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, null, qa));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.SA, null, qa));
        assertThrows(ForbiddenException.class, () -> policy.requireReviewer(runId, TeamRole.QA, UUID.randomUUID(), qa));
        qa.setTeamRole(TeamRole.DEV);
        assertDoesNotThrow(() -> policy.requireReviewer(runId, TeamRole.QA, qa.getId(), qa));
    }

    private void benchmarkMode(ru.hgd.sdlc.domain.benchmark.BenchGatesMode mode) {
        run.setLaunchSource(ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK);
        var suite = ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity.builder().id(UUID.randomUUID()).gates(mode).build();
        var cell = ru.hgd.sdlc.domain.benchmark.BenchCellEntity.builder().id(UUID.randomUUID()).suiteId(suite.getId()).runId(runId).build();
        when(benchmarks.findCellByRunId(runId)).thenReturn(Optional.of(cell));
        when(benchmarks.findSuiteById(suite.getId())).thenReturn(Optional.of(suite));
    }
}
