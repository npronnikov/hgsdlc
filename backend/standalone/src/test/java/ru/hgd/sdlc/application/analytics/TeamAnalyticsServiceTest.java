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

import ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage;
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
    private final ObjectMapper mapper = spy(new ObjectMapper());
    private final UUID teamId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final Instant end = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
    private TeamAnalyticsService service;

    @BeforeEach
    void setUp() {
        service = new TeamAnalyticsService(teams, projects, users, runs, mapper, new AnalyticsErrorProperties());
        when(teams.findAllByOrderByNameAsc()).thenReturn(List.of(Team.builder().id(teamId).name("Platform").build()));
        when(projects.findAllByOrderByUpdatedAtDesc()).thenReturn(List.of(
                Project.builder().id(projectId).teamId(teamId).name("API").build()));
        when(users.findAllByOrderByCreatedAtAsc()).thenReturn(List.of(
                User.builder().id(UUID.randomUUID()).username("anna").displayName("Anna").teamId(teamId).enabled(true).build(),
                User.builder().id(UUID.randomUUID()).username("idle").displayName("Idle").teamId(teamId).enabled(true).build()));
    }

    @Test
    void countsOutcomesAndComputesSuccessShareOfAllFinishedRuns() {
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
        assertThat(result.summary().successRate()).isEqualTo(50.0);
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
    void averagesAiExecutionsIndividuallyAndKeepsPartialRunTotalsVisible() {
        UUID completeRunId = UUID.randomUUID();
        UUID partialRunId = UUID.randomUUID();
        AnalyticsRun completeRun = run(completeRunId, "anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        AnalyticsRun partialRun = run(partialRunId, "anna", RunStatus.CANCELLED, end.minusSeconds(120), 600, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(completeRun, partialRun));
        when(runs.findFinishedManualByUsername(anyCollection(), any(), any(), eq("anna")))
                .thenReturn(List.of(completeRun, partialRun));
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
        assertThat(result.summary().averageAiExecutionMinutes()).isCloseTo(4.0 / 3, within(1e-10));
        assertThat(result.summary().aiTimingCoverage()).isEqualTo(3);
        assertThat(result.summary().averageHumanWaitMinutes()).isEqualTo(1.5);
        assertThat(result.summary().humanWaitTimingCoverage()).isEqualTo(2);

        var details = service.memberRuns("7d", teamId, projectId, "anna").runs();
        var complete = details.stream().filter(run -> run.id().equals(completeRunId)).findFirst().orElseThrow();
        assertThat(complete.aiExecutionMinutes()).isEqualTo(3.0);
        assertThat(complete.averageAiExecutionMinutes()).isEqualTo(1.5);
        assertThat(complete.aiExecutionComplete()).isTrue();
        assertThat(complete.humanWaitMinutes()).isEqualTo(3.0);
        assertThat(complete.humanWaitComplete()).isTrue();
        var partial = details.stream().filter(run -> run.id().equals(partialRunId)).findFirst().orElseThrow();
        assertThat(partial.aiExecutionMinutes()).isEqualTo(1.0);
        assertThat(partial.averageAiExecutionMinutes()).isEqualTo(1.0);
        assertThat(partial.aiExecutionComplete()).isFalse();
        assertThat(partial.humanWaitMinutes()).isZero();
        assertThat(partial.humanWaitComplete()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {2, 169, 171})
    void preservesSecondsInTimingDetailsAndAggregates(int seconds) {
        UUID runId = UUID.randomUUID();
        AnalyticsRun finished = run(runId, "anna", RunStatus.COMPLETED, end.minusSeconds(60), seconds, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(finished));
        when(runs.findFinishedManualByUsername(anyCollection(), any(), any(), eq("anna"))).thenReturn(List.of(finished));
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
    void runsWithoutAiAndInvalidIntervalsDoNotDiluteAiAverage() {
        UUID runId = UUID.randomUUID();
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run(runId, "anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(120), 600, null)));
        when(runs.findAiNodeIntervals(anyCollection())).thenReturn(List.of(
                interval(runId, 180, 120), interval(runId, 120, 0),
                interval(runId, 60, null), interval(runId, 0, 30)));
        var result = service.teams("7d", teamId, projectId);
        assertThat(result.summary().averageAiExecutionMinutes()).isEqualTo(1.5);
        assertThat(result.summary().aiTimingCoverage()).isEqualTo(2);
        assertThat(result.summary().aiNodeCount()).isEqualTo(4);
        when(runs.findAiNodeIntervals(anyCollection())).thenReturn(List.of(interval(runId, 60, null)));
        assertThat(service.teams("7d", teamId, projectId).summary().averageAiExecutionMinutes()).isNull();
        when(runs.findAiNodeIntervals(anyCollection())).thenReturn(List.of());
        assertThat(service.teams("7d", teamId, projectId).summary().averageAiExecutionMinutes()).isNull();
    }

    @Test
    void averagesIndividualHumanIntervalsAndReportsCoverage() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run(first, "anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null),
                run(second, "anna", RunStatus.CANCELLED, end.minusSeconds(120), 600, null)));
        when(runs.findHumanWaitIntervals(anyCollection())).thenReturn(List.of(
                interval(first, 60, 0), interval(first, 120, 0), interval(second, 300, 0),
                interval(second, 30, null), interval(second, 0, 10)));
        var summary = service.teams("7d", teamId, projectId).summary();
        assertThat(summary.averageHumanWaitMinutes()).isCloseTo(8.0 / 3, within(1e-10));
        assertThat(summary.humanWaitTimingCoverage()).isEqualTo(3);
        assertThat(summary.humanGateCount()).isEqualTo(5);
        when(runs.findHumanWaitIntervals(anyCollection())).thenReturn(List.of(interval(first, 30, null)));
        assertThat(service.teams("7d", teamId, projectId).summary().averageHumanWaitMinutes()).isNull();
    }

    @Test
    void aggregatesTokenComponentsWithIndependentCoverage() {
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600,
                        "{\"known\":true,\"input_tokens\":100,\"output_tokens\":20,\"cached_input_tokens\":30,\"cache_read_input_tokens\":30,\"cache_creation_input_tokens\":500}"),
                run("anna", RunStatus.FAILED, end.minusSeconds(60), 600,
                        "{\"known\":true,\"input_tokens\":50,\"output_tokens\":0,\"cache_read_input_tokens\":10}"),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, "{\"known\":true,\"total_tokens\":1000}"),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600,
                        "{\"known\":true,\"missing_node_executions\":1,\"input_tokens\":900}"),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, "invalid")));
        var summary = service.teams("7d", teamId, projectId).summary();
        assertThat(summary.inputTokens().value()).isEqualTo(150);
        assertThat(summary.outputTokens().value()).isEqualTo(20);
        assertThat(summary.cacheHitTokens().value()).isNull();
        assertThat(summary.inputTokens().coverage()).isEqualTo(2);
        assertThat(summary.outputTokens().coverage()).isEqualTo(2);
        assertThat(summary.cacheHitTokens().coverage()).isZero();
    }

    @Test
    void parsesEachCurrentRunOnceAndPreservesLegacyTotalAndComponentValidationAcrossScopes() throws Exception {
        String fractional = "{\"known\":true,\"total_tokens\":12.9,\"input_tokens\":2.5,\"output_tokens\":0}";
        String partial = "{\"known\":true,\"total_tokens\":-1,\"input_tokens\":3,\"output_tokens\":2}";
        String outOfRange = "{\"known\":true,\"total_tokens\":9223372036854775808,\"input_tokens\":9223372036854775808}";
        String missing = "{\"known\":true,\"missing_node_executions\":1,\"total_tokens\":100,\"input_tokens\":90}";
        String invalid = "invalid token JSON";
        String previous = "{\"known\":true,\"total_tokens\":300}";
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(
                run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, fractional),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(120), 600, partial),
                run("anna", RunStatus.FAILED, end.minusSeconds(180), 600, outOfRange),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(240), 600, missing),
                run("anna", RunStatus.FAILED, end.minusSeconds(300), 600, invalid),
                run("anna", RunStatus.COMPLETED, end.minusSeconds(8 * 86400L), 600, previous)));

        var result = service.teams("7d", teamId, projectId);
        var team = result.teams().getFirst();
        var member = team.members().stream().filter(m -> m.username().equals("anna")).findFirst().orElseThrow();
        for (var metrics : List.of(result.summary(), team.metrics(), member.metrics())) {
            assertThat(metrics.knownTokens()).isEqualTo(12);
            assertThat(metrics.tokenCoverage()).isEqualTo(1);
            assertThat(metrics.inputTokens().value()).isEqualTo(3);
            assertThat(metrics.inputTokens().coverage()).isEqualTo(1);
            assertThat(metrics.outputTokens().value()).isEqualTo(2);
            assertThat(metrics.outputTokens().coverage()).isEqualTo(2);
        }
        for (String json : List.of(fractional, partial, outOfRange, missing, invalid)) {
            verify(mapper).readTree(json);
        }
        verify(mapper, never()).readTree(previous);
    }

    @Test
    void sumsCacheReadsAcrossExecutionsAfterDeduplicatingAliases() {
        var mixed = run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600,
                "{\"known\":true,\"cached_input_tokens\":100,\"cache_read_input_tokens\":80}");
        var duplicate = run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        var unknown = run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(mixed, duplicate, unknown));
        when(runs.findAiNodeTokenUsage(anyCollection())).thenReturn(List.of(
                new AnalyticsNodeTokenUsage(mixed.id(), "{\"known\":true,\"cached_input_tokens\":100}"),
                new AnalyticsNodeTokenUsage(mixed.id(), "{\"known\":true,\"cache_read_input_tokens\":80}"),
                new AnalyticsNodeTokenUsage(duplicate.id(), "{\"known\":true,\"cached_input_tokens\":30,\"cache_read_input_tokens\":30,\"cache_creation_input_tokens\":500}"),
                new AnalyticsNodeTokenUsage(unknown.id(), "{\"known\":true,\"cached_input_tokens\":900}"),
                new AnalyticsNodeTokenUsage(unknown.id(), null)));
        var result = service.teams("7d", teamId, projectId);
        assertThat(result.summary().cacheHitTokens().value()).isEqualTo(210);
        assertThat(result.summary().cacheHitTokens().coverage()).isEqualTo(2);
        assertThat(result.teams().getFirst().metrics().cacheHitTokens()).isEqualTo(result.summary().cacheHitTokens());
    }

    @Test
    void usesDatabasePercentilesAndPassesOnlyCurrentRunIds() {
        var human = run("anna", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        var automated = run("system", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        var previous = run("anna", RunStatus.COMPLETED, end.minusSeconds(8 * 86400), 600, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(human, automated, previous));
        when(runs.findHumanWaitPercentiles(anyCollection())).thenReturn(List.of(
                new ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile("SUMMARY", null, null, 18.0),
                new ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile("TEAM", teamId, null, 18.0),
                new ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile("MEMBER", teamId, "anna", 12.0),
                new ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile("AUTOMATION", teamId, null, 20.0)));
        var result = service.teams("7d", teamId, projectId);
        assertThat(result.summary().p90AverageHumanWaitMinutes()).isEqualTo(18.0);
        assertThat(result.teams().getFirst().metrics().p90AverageHumanWaitMinutes()).isEqualTo(18.0);
        assertThat(result.teams().getFirst().automation().p90AverageHumanWaitMinutes()).isEqualTo(20.0);
        assertThat(result.teams().getFirst().members().stream().filter(m -> m.username().equals("anna"))
                .findFirst().orElseThrow().metrics().p90AverageHumanWaitMinutes()).isEqualTo(12.0);
        verify(runs).findHumanWaitPercentiles(argThat(ids -> ids.size() == 2 && ids.contains(human.id()) && ids.contains(automated.id())));
    }

    @Test
    void includesInitiatorsOutsideCurrentRosterAndKeepsTeamScopeForDetails() {
        AnalyticsRun former = run("former", RunStatus.COMPLETED, end.minusSeconds(60), 600, null);
        when(runs.findFinished(anyCollection(), any(), any())).thenReturn(List.of(former));
        when(runs.findFinishedManualByUsername(anyCollection(), any(), any(), eq("former"))).thenReturn(List.of(former));
        var result = service.teams("7d", teamId, projectId);
        assertThat(result.teams().getFirst().members()).anySatisfy(member -> {
            assertThat(member.username()).isEqualTo("former");
            assertThat(member.currentMember()).isFalse();
        });
        assertThat(service.memberRuns("7d", teamId, projectId, "former").runs()).hasSize(1);
        assertThat(service.memberRuns("7d", teamId, projectId, "idle").runs()).isEmpty();
        assertThatThrownBy(() -> service.memberRuns("7d", UUID.randomUUID(), null, "former"))
                .isInstanceOf(NotFoundException.class);
        verify(runs).findFinishedManualByUsername(argThat(ids -> ids.size() == 1 && ids.contains(projectId)),
                eq(end.minusSeconds(7 * 86400L)), eq(end), eq("former"));
        verify(runs).findFinishedManualByUsername(anyCollection(), any(), any(), eq("idle"));
        verify(runs, times(1)).findFinished(anyCollection(), any(), any());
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
