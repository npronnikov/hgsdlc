package ru.hgd.sdlc.application.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.analytics.port.out.AnalyticsRunRepository;
import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TeamAnalyticsServiceTest {
    private final TeamRepository teams = mock(TeamRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AnalyticsRunRepository runs = mock(AnalyticsRunRepository.class);
    private final UUID teamId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final Instant end = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
    private TeamAnalyticsService service;

    @BeforeEach
    void setUp() {
        service = new TeamAnalyticsService(teams, projects, users, runs, new ObjectMapper());
        when(teams.findAllByOrderByNameAsc()).thenReturn(List.of(Team.builder().id(teamId).name("Platform").build()));
        when(projects.findAllByOrderByUpdatedAtDesc()).thenReturn(List.of(
                Project.builder().id(projectId).teamId(teamId).name("API").build()));
        when(users.findAllByOrderByCreatedAtAsc()).thenReturn(List.of(
                User.builder().id(UUID.randomUUID()).username("anna").displayName("Anna").teamId(teamId).enabled(true).build(),
                User.builder().id(UUID.randomUUID()).username("idle").displayName("Idle").teamId(teamId).enabled(true).build()));
    }

    @Test
    void countsOutcomesAndComparesEqualPeriodsWithoutTreatingCancellationAsFailure() {
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, "{\"known\":true,\"total_tokens\":120}"),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(120), 1200, null),
                run("anna", RunStatus.CRASHED, end.minusSeconds(180), 90, null),
                run("anna", RunStatus.CANCELLED, end.minusSeconds(240), 60, null),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(31 * 86400L), 300, null)));
        var result = service.teams("30d", null, null);
        assertThat(result.summary().successful()).isEqualTo(2);
        assertThat(result.summary().failed()).isEqualTo(1);
        assertThat(result.summary().cancelled()).isEqualTo(1);
        assertThat(result.summary().successRate()).isEqualTo(66.7);
        assertThat(result.summary().previousSuccessful()).isEqualTo(1);
        assertThat(result.summary().medianDurationMinutes()).isEqualTo(15.0);
        assertThat(result.summary().knownTokens()).isEqualTo(120);
        assertThat(result.summary().tokenCoverage()).isEqualTo(1);
        assertThat(result.teams().getFirst().members()).hasSize(2);
        var idle = result.teams().getFirst().members().stream().filter(m -> m.username().equals("idle")).findFirst().orElseThrow();
        assertThat(idle.metrics().successRate()).isNull();
        assertThat(result.summary().activeMembers()).isEqualTo(1);
    }

    @Test
    void averagesOnlyCompleteTimingDataAndKeepsPartialRunTotalsVisible() {
        UUID completeRunId = UUID.randomUUID();
        UUID partialRunId = UUID.randomUUID();
        AnalyticsRun completeRun = run(completeRunId, "anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        AnalyticsRun partialRun = run(partialRunId, "anna", RunStatus.CANCELLED, end.minusSeconds(120), 600, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(completeRun, partialRun));
        when(runs.findAiNodeIntervals(anyCollection())).thenReturn(List.of(
                interval(completeRunId, 180, 120),
                interval(completeRunId, 120, 0),
                interval(partialRunId, 180, 120),
                interval(partialRunId, 60, null)
        ));
        when(runs.findHumanWaitIntervals(anyCollection())).thenReturn(List.of(
                interval(completeRunId, 180, 60),
                interval(completeRunId, 60, 0)
        ));

        var result = service.teams("7d", teamId, projectId);
        assertThat(result.summary().averageAiExecutionMinutes()).isEqualTo(3.0);
        assertThat(result.summary().aiTimingCoverage()).isEqualTo(1);
        assertThat(result.summary().averageHumanWaitMinutes()).isEqualTo(1.5);
        assertThat(result.summary().humanWaitTimingCoverage()).isEqualTo(2);

        var details = service.memberRuns("7d", teamId, projectId, "anna").runs();
        var complete = details.stream().filter(run -> run.id().equals(completeRunId)).findFirst().orElseThrow();
        assertThat(complete.aiExecutionMinutes()).isEqualTo(3.0);
        assertThat(complete.aiExecutionComplete()).isTrue();
        assertThat(complete.humanWaitMinutes()).isEqualTo(3.0);
        assertThat(complete.humanWaitComplete()).isTrue();
        var partial = details.stream().filter(run -> run.id().equals(partialRunId)).findFirst().orElseThrow();
        assertThat(partial.aiExecutionMinutes()).isEqualTo(1.0);
        assertThat(partial.aiExecutionComplete()).isFalse();
        assertThat(partial.humanWaitMinutes()).isZero();
        assertThat(partial.humanWaitComplete()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {2, 169, 171})
    void preservesSecondsInTimingDetailsAndAggregates(int seconds) {
        UUID runId = UUID.randomUUID();
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run(runId, "anna", RunStatus.COMPLETED, end.minusSeconds(60), seconds, null)));
        var timing = new AnalyticsTimingInterval(runId, end.minusSeconds(60 + seconds), end.minusSeconds(60));
        when(runs.findAiNodeIntervals(anyCollection())).thenReturn(List.of(timing));
        when(runs.findHumanWaitIntervals(anyCollection())).thenReturn(List.of(timing));

        double expectedMinutes = seconds / 60.0;
        var result = service.teams("7d", teamId, projectId);
        var team = result.teams().getFirst();
        var member = team.members().stream().filter(m -> m.username().equals("anna")).findFirst().orElseThrow();
        for (var metrics : List.of(result.summary(), team.metrics(), member.metrics())) {
            assertThat(metrics.medianDurationMinutes()).isCloseTo(expectedMinutes, within(1e-10));
            assertThat(metrics.averageAiExecutionMinutes()).isCloseTo(expectedMinutes, within(1e-10));
            assertThat(metrics.averageHumanWaitMinutes()).isCloseTo(expectedMinutes, within(1e-10));
        }
        var detail = service.memberRuns("7d", teamId, projectId, "anna").runs().getFirst();
        assertThat(detail.durationMinutes()).isCloseTo(expectedMinutes, within(1e-10));
        assertThat(detail.aiExecutionMinutes()).isCloseTo(expectedMinutes, within(1e-10));
        assertThat(detail.humanWaitMinutes()).isCloseTo(expectedMinutes, within(1e-10));
    }

    @Test
    void includesInitiatorsOutsideCurrentRosterAndKeepsTeamScopeForDetails() {
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run("former", RunStatus.COMPLETED, end.minusSeconds(60), 600, null)));
        var result = service.teams("7d", teamId, projectId);
        assertThat(result.teams().getFirst().members()).anySatisfy(member -> {
            assertThat(member.username()).isEqualTo("former");
            assertThat(member.currentMember()).isFalse();
        });
        assertThat(service.memberRuns("7d", teamId, projectId, "former").runs()).hasSize(1);
        assertThat(service.memberRuns("7d", teamId, projectId, "idle").runs()).isEmpty();
        assertThatThrownBy(() -> service.memberRuns("7d", UUID.randomUUID(), null, "former"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void rejectsInaccessibleFiltersBeforeReadingRuns() {
        assertThatThrownBy(() -> service.teams("30d", UUID.randomUUID(), null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.teams("30d", null, UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(runs);
    }

    @Test
    void rejectsUnsupportedPeriodBeforeReadingRuns() {
        assertThatThrownBy(() -> service.teams("365d", null, null)).isInstanceOf(ValidationException.class);
        verifyNoInteractions(runs);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ru.hgd.sdlc.domain.execution.RunLaunchSource.class,
            names = {"SCHEDULE", "EXTERNAL_API"})
    void automatedRunsDoNotBecomeHumanAuthorsOrMemberDetails(ru.hgd.sdlc.domain.execution.RunLaunchSource source) {
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                new AnalyticsRun(UUID.randomUUID(), projectId, "system", "flow@1", RunStatus.COMPLETED,
                        end.minusSeconds(120), end.minusSeconds(60), null, null, source, null)));
        var result = service.teams("7d", teamId, null);
        assertThat(result.summary().successful()).isEqualTo(1);
        assertThat(result.summary().activeMembers()).isZero();
        assertThat(result.teams().getFirst().automation().successful()).isEqualTo(1);
        assertThat(result.teams().getFirst().members()).noneMatch(m -> m.username().equals("system"));
        assertThat(service.memberRuns("7d", teamId, null, "system").runs()).isEmpty();
    }

    private AnalyticsRun run(String user, RunStatus status, Instant finished, long seconds, String tokens) {
        return run(UUID.randomUUID(), user, status, finished, seconds, tokens);
    }

    private AnalyticsRun run(UUID id, String user, RunStatus status, Instant finished, long seconds, String tokens) {
        return new AnalyticsRun(id, projectId, user, "flow@1", status,
                finished.minusSeconds(seconds), finished, tokens, status == RunStatus.CRASHED ? "TIMEOUT" : null,
                "system".equals(user) ? ru.hgd.sdlc.domain.execution.RunLaunchSource.SCHEDULE : ru.hgd.sdlc.domain.execution.RunLaunchSource.RUN_CONSOLE,
                null);
    }

    private AnalyticsTimingInterval interval(UUID runId, long startedSecondsBeforeEnd, Integer finishedSecondsBeforeEnd) {
        return new AnalyticsTimingInterval(runId, end.minusSeconds(startedSecondsBeforeEnd),
                finishedSecondsBeforeEnd == null ? null : end.minusSeconds(finishedSecondsBeforeEnd));
    }
}
