package ru.hgd.sdlc.adapters.rest.analytics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Supplier;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class AnalyticsControllerTest extends RuntimeIntegrationTestBase {
    private Project project;
    private String admin;
    private Instant end;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        admin = loginAsAdmin();
        project = createProject("https://example.com/analytics.git");
        end = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    @Test
    void scopesPeriodAndExcludesDebugAndBenchmarkRunsInRealQuery() throws Exception {
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.FAILED, end.minusSeconds(2), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.CRASHED, end.minusSeconds(3), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.CANCELLED, end.minusSeconds(4), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(7 * 86400L), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(7 * 86400L + 1), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end, false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), true, RunLaunchSource.FLOW_DEBUGGER, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, RunLaunchSource.BENCHMARK, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, RunLaunchSource.RUN_CONSOLE, "benchmark:test@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(8 * 86400L), false, RunLaunchSource.BENCHMARK, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(8 * 86400L), false, RunLaunchSource.RUN_CONSOLE, "benchmark:test@1");
        var teamResponse = mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful").value(2))
                .andExpect(jsonPath("$.data.summary.failed").value(2))
                .andExpect(jsonPath("$.data.summary.cancelled").value(1))
                .andExpect(jsonPath("$.data.summary.success_rate").value(40.0))
                .andExpect(jsonPath("$.data.summary.previous_successful").value(1))
                .andReturn().getResponse();
        var teamSummary = objectMapper.readTree(teamResponse.getContentAsString()).path("data").path("summary");
        mockMvc.perform(get("/api/analytics/projects/{id}/autonomy", project.getId()).param("period", "7d")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful_runs_current").value(teamSummary.path("successful").asInt()))
                .andExpect(jsonPath("$.data.summary.successful_runs_previous").value(teamSummary.path("previous_successful").asInt()));
    }

    @ParameterizedTest
    @ValueSource(ints = {7, 30, 90})
    void manualAndRetentionPurgeReduceBothAnalyticsPeriodsAndRemovePurgedFacts(int days) throws Exception {
        String period = days + "d";
        var recent = saveRun(RunStatus.COMPLETED, end.minus(Duration.ofDays(1)), false, RunLaunchSource.RUN_CONSOLE, "recent@1");
        var expiredCurrent = saveRun(RunStatus.COMPLETED, end.minus(Duration.ofDays(5)), false, RunLaunchSource.RUN_CONSOLE, "expired-current@1");
        saveRun(RunStatus.COMPLETED, end.minus(Duration.ofDays(days + 2)), false, RunLaunchSource.RUN_CONSOLE, "expired-previous@1");
        saveRun(RunStatus.COMPLETED, end.minus(Duration.ofDays(days + 5)), false, RunLaunchSource.RUN_CONSOLE, "manual-previous@1");
        saveNodeInterval(expiredCurrent.getId(), "ai", expiredCurrent.getStartedAt(), expiredCurrent.getFinishedAt());
        saveGateInterval(expiredCurrent.getId(), GateKind.HUMAN_INPUT, expiredCurrent.getStartedAt(), expiredCurrent.getFinishedAt());
        saveAudit(expiredCurrent.getId(), AuditEvent.GATE_REWORK_REQUESTED);
        jdbcTemplate.update("UPDATE audit_events SET event_time=? WHERE run_id=?", expiredCurrent.getFinishedAt(), expiredCurrent.getId());

        assertPurgeAnalytics(period, 2, 2, 1, 4);
        mockMvc.perform(post("/api/runs/purge")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("delete_before", end.minus(Duration.ofDays(days + 3)).toString(), "dry_run", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidate_run_count").value(1));
        assertPurgeAnalytics(period, 2, 1, 1, 3);

        var useCase = fixtureContext.getBean(RunPurgeUseCase.class);
        var template = new TransactionTemplate(fixtureContext.getBean(PlatformTransactionManager.class));
        var outcome = useCase.purgeExpired(end.minus(Duration.ofDays(3)), UUID.randomUUID(), new RunPurgeUseCase.TransactionRunner() {
            @Override public <T> T transaction(Supplier<T> operation) { return template.execute(status -> operation.get()); }
        });
        assertThat(outcome.processed()).isEqualTo(2);
        assertThat(outcome.incomplete()).isFalse();
        assertPurgeAnalytics(period, 1, 0, 0, 1);
        mockMvc.perform(get("/api/analytics/members/runs").param("period", period)
                        .param("team_id", project.getTeamId().toString()).param("project_id", project.getId().toString())
                        .param("username", "anna").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[*].id").value(org.hamcrest.Matchers.contains(recent.getId().toString())));
    }

    private void assertPurgeAnalytics(String period, int successful, int previousSuccessful, int retainedFacts, int flows) throws Exception {
        mockMvc.perform(get("/api/analytics/teams").param("period", period).param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful").value(successful))
                .andExpect(jsonPath("$.data.summary.previous_successful").value(previousSuccessful))
                .andExpect(jsonPath("$.data.summary.ai_node_count").value(retainedFacts))
                .andExpect(jsonPath("$.data.summary.human_gate_count").value(retainedFacts))
                .andExpect(jsonPath("$.data.summary.rework_count").value(retainedFacts));
        mockMvc.perform(get("/api/analytics/projects/{id}/autonomy", project.getId()).param("period", period)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful_runs_current").value(successful))
                .andExpect(jsonPath("$.data.summary.successful_runs_previous").value(previousSuccessful))
                .andExpect(jsonPath("$.data.summary.delta_successful_runs").value(successful - previousSuccessful))
                .andExpect(jsonPath("$.data.summary.input_gate_wait_minutes_total").value(retainedFacts))
                .andExpect(jsonPath("$.data.flows.length()").value(flows));
    }

    @Test
    void memberDetailsQueryReturnsOnlyFinishedManualRunsForSelectedActorProjectAndPeriod() throws Exception {
        var first = saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var atStart = saveRun(RunStatus.FAILED, end.minusSeconds(7 * 86400L), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(project, "bob", RunStatus.COMPLETED, end.minusSeconds(2), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var otherProject = createProject("https://example.com/other-analytics.git");
        saveRun(otherProject, "anna", RunStatus.COMPLETED, end.minusSeconds(2), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(3), false, RunLaunchSource.SCHEDULE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(4), false, RunLaunchSource.EXTERNAL_API, "flow@1");
        var oldScheduled = saveRun(RunStatus.COMPLETED, end.minusSeconds(5), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        oldScheduled.setScheduleId(UUID.randomUUID());
        runRepository.save(oldScheduled);
        saveRun(RunStatus.COMPLETED, end.minusSeconds(6), true, RunLaunchSource.FLOW_DEBUGGER, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(7), false, RunLaunchSource.BENCHMARK, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(8), false, RunLaunchSource.RUN_CONSOLE, "benchmark:test@1");
        saveRun(RunStatus.RUNNING, end.minusSeconds(9), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(7 * 86400L + 1), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveRun(RunStatus.COMPLETED, end, false, RunLaunchSource.RUN_CONSOLE, "flow@1");

        mockMvc.perform(get("/api/analytics/members/runs").param("period", "7d")
                        .param("team_id", project.getTeamId().toString()).param("project_id", project.getId().toString())
                        .param("username", "anna").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[*].id").value(org.hamcrest.Matchers.contains(
                        first.getId().toString(), atStart.getId().toString())));
    }

    @Test
    void countsReworksAndOnlyCompletedTakeoversForSelectedRuns() throws Exception {
        var current = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var previous = saveRun(RunStatus.COMPLETED, end.minusSeconds(8 * 86400L), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var debug = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), true, RunLaunchSource.FLOW_DEBUGGER, "flow@1");
        for (String event : java.util.List.of(AuditEvent.GATE_REWORK_REQUESTED, AuditEvent.GATE_REWORK_REQUESTED,
                AuditEvent.HUMAN_TAKEOVER_STARTED, AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                AuditEvent.HUMAN_TAKEOVER_STARTED, AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED,
                AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED)) {
            saveAudit(current.getId(), event);
        }
        saveAudit(previous.getId(), AuditEvent.GATE_REWORK_REQUESTED);
        saveAudit(debug.getId(), AuditEvent.HUMAN_TAKEOVER_COMPLETED);
        mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.rework_count").value(2))
                .andExpect(jsonPath("$.data.summary.completed_takeover_count").value(1))
                .andExpect(jsonPath("$.data.teams[0].metrics.rework_count").value(2))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.completed_takeover_count")
                        .value(org.hamcrest.Matchers.contains(1)));
        mockMvc.perform(get("/api/analytics/members/runs").param("period", "7d")
                        .param("team_id", project.getTeamId().toString()).param("project_id", project.getId().toString())
                        .param("username", "anna").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[0].rework_count").value(2))
                .andExpect(jsonPath("$.data.runs[0].completed_takeover_count").value(1))
                .andExpect(jsonPath("$.data.runs[0].average_ai_execution_minutes").isEmpty());
    }

    @Test
    void sumsCacheReadsFromDifferentAiExecutions() throws Exception {
        var run = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveNodeInterval(run.getId(), "ai", end.minusSeconds(180), end.minusSeconds(120));
        jdbcTemplate.update("update node_executions set token_usage_json = ? where run_id = ?",
                "{\"known\":true,\"cached_input_tokens\":100,\"cache_read_input_tokens\":100}", run.getId());
        saveNodeInterval(run.getId(), "ai", end.minusSeconds(120), end.minusSeconds(60));
        jdbcTemplate.update("update node_executions set token_usage_json = ? where run_id = ? and token_usage_json is null",
                "{\"known\":true,\"cache_read_input_tokens\":80}", run.getId());
        saveNodeInterval(run.getId(), "script", end.minusSeconds(120), end.minusSeconds(60));
        mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.cache_hit_tokens.value").value(180))
                .andExpect(jsonPath("$.data.summary.cache_hit_tokens.coverage").value(1))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.cache_hit_tokens.value")
                        .value(org.hamcrest.Matchers.contains(180)));
    }

    @Test
    void databasePercentileUsesPerRunHumanWaitAveragesInsteadOfIndividualIntervals() throws Exception {
        for (int i = 1; i <= 10; i++) {
            var run = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
            saveGateInterval(run.getId(), GateKind.HUMAN_INPUT, end.minusSeconds(60 + i * 60), end.minusSeconds(60));
            saveGateInterval(run.getId(), GateKind.HUMAN_APPROVAL, end.minusSeconds(60 + i * 180), end.minusSeconds(60));
            saveGateInterval(run.getId(), GateKind.HUMAN_INPUT, end.minusSeconds(60000), null);
            saveNodeInterval(run.getId(), "ai", end.minusSeconds(60000), end.minusSeconds(60));
        }
        saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var previous = saveRun(RunStatus.COMPLETED, end.minusSeconds(8 * 86400), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveGateInterval(previous.getId(), GateKind.HUMAN_INPUT, end.minusSeconds(60000), end.minusSeconds(60));
        mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.p90_average_human_wait_minutes").value(18.0))
                .andExpect(jsonPath("$.data.teams[0].metrics.p90_average_human_wait_minutes").value(18.0))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.p90_average_human_wait_minutes")
                        .value(org.hamcrest.Matchers.contains(18.0)));
    }

    private void saveAudit(UUID runId, String eventType) {
        auditEventRepository.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(runId)
                .eventType(eventType).eventTime(end.minusSeconds(120)).actorType(ActorType.HUMAN)
                .actorId("anna").payloadJson("{}").build());
    }

    @Test
    void classifiesFailedRunsUsingErrorCodeListsFromApplicationConfiguration() throws Exception {
        saveRunWithError(RunStatus.FAILED, " checkout_failed ");
        saveRunWithError(RunStatus.FAILED, "ACP_TIMEOUT");
        saveRunWithError(RunStatus.CRASHED, "RUNTIME_CRASHED");
        saveRunWithError(RunStatus.FAILED, "UNLISTED_ERROR");
        saveRunWithError(RunStatus.FAILED, null);
        // Stale error codes on non-failed outcomes must not contribute to error categories.
        saveRunWithError(RunStatus.COMPLETED, "CHECKOUT_FAILED");
        saveRunWithError(RunStatus.CANCELLED, "ACP_TIMEOUT");
        var previous = saveRun(RunStatus.FAILED, end.minusSeconds(8 * 86400L), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        previous.setErrorCode("ACP_TIMEOUT");
        runRepository.save(previous);
        mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.failed").value(5))
                .andExpect(jsonPath("$.data.summary.application_errors").value(2))
                .andExpect(jsonPath("$.data.summary.human_errors").value(1))
                .andExpect(jsonPath("$.data.teams[0].metrics.application_errors").value(2))
                .andExpect(jsonPath("$.data.teams[0].metrics.human_errors").value(1))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.application_errors")
                        .value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.human_errors")
                        .value(org.hamcrest.Matchers.contains(1)));
    }

    private void saveRunWithError(RunStatus status, String code) {
        var run = saveRun(status, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        run.setErrorCode(code);
        runRepository.save(run);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ADMIN", "FLOW_CONFIGURATOR", "PRODUCT_OWNER", "TEAM_MEMBER"})
    void allRolesSeeOtherTeamsAnalyticsWithoutOpeningTheirProjects(String role) throws Exception {
        UUID userId = UUID.randomUUID(), ownTeamId = UUID.randomUUID();
        String username = "analytics-" + userId;
        jdbcTemplate.update("insert into teams (id, name, default_team, status, resource_version, created_at, updated_at) values (?, 'Other team', false, 'ACTIVE', 0, ?, ?)",
                ownTeamId, Instant.now(), Instant.now());
        String hash = jdbcTemplate.queryForObject("select password_hash from users where username='admin'", String.class);
        boolean global = role.equals("ADMIN") || role.equals("FLOW_CONFIGURATOR");
        jdbcTemplate.update("insert into users (id, username, display_name, password_hash, role, global_role, team_role, team_id, enabled, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, true, ?)",
                userId, username, "Reader", hash, role, global ? role : null, global ? null : role, global ? null : ownTeamId, Instant.now());
        String token = login(username, "admin");
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        mockMvc.perform(get("/api/analytics/options").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.projects[?(@.id == '" + project.getId() + "')]").isNotEmpty());
        mockMvc.perform(get("/api/analytics/teams").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.summary.successful").value(1));
        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("username", "anna").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.runs.length()").value(1));
        mockMvc.perform(get("/api/analytics/projects/{id}/autonomy", project.getId()).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        if (!global) {
            mockMvc.perform(get("/api/projects/{id}", project.getId()).header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void analyticsStillRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/analytics/options")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/analytics/teams")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString()).param("username", "anna"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/analytics/projects/{id}/autonomy", project.getId())).andExpect(status().isUnauthorized());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(ru.hgd.sdlc.domain.auth.TeamRole.class)
    void everyCanonicalTeamRoleCanReadAnalytics(ru.hgd.sdlc.domain.auth.TeamRole role) throws Exception {
        String username = "analytics-" + role.name().toLowerCase(java.util.Locale.ROOT);
        createTeamUser(username, "test", role, project.getTeamId());
        String token = login(username, "test");
        mockMvc.perform(get("/api/analytics/options").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/analytics/teams").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void disabledUserCannotReadAnalyticsWithExistingSession() throws Exception {
        var user = createTeamUser("analytics-disabled", "test", ru.hgd.sdlc.domain.auth.TeamRole.TEAM_MEMBER, project.getTeamId());
        String token = login(user.getUsername(), "test");
        user.setEnabled(false);
        userRepository.save(user);
        mockMvc.perform(get("/api/analytics/options").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/analytics/options", "/api/analytics/teams", "/api/analytics/members/runs", "/api/analytics/projects/%s/autonomy"
    })
    void projectScopedApiKeyCannotReadUserAnalytics(String path) throws Exception {
        Project allowedProject = createProject("https://example.com/allowed.git");
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "name", "analytics-boundary-test",
                "expires_at", Instant.now().plusSeconds(86400).toString(),
                "allowed_project_ids", java.util.Set.of(allowedProject.getId().toString())
        ));
        var response = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String key = objectMapper.readTree(response.getContentAsString()).path("data").path("api_key").asText();
        org.junit.jupiter.api.Assertions.assertFalse(key.isBlank());
        mockMvc.perform(get(path.formatted(project.getId()))
                        .param("project_id", project.getId().toString())
                        .param("team_id", project.getTeamId().toString()).param("username", "anna")
                        .header("Authorization", "ApiKey " + key))
                .andExpect(status().isForbidden());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = RunLaunchSource.class, names = {"SCHEDULE", "EXTERNAL_API"})
    void automatedRunsStayInTeamTotalsButNotParticipantResults(RunLaunchSource source) throws Exception {
        saveRun(RunStatus.COMPLETED, end.minusSeconds(1), false, source, "flow@1");
        mockMvc.perform(get("/api/analytics/teams").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful").value(1))
                .andExpect(jsonPath("$.data.summary.active_members").value(0))
                .andExpect(jsonPath("$.data.teams[0].automation.successful").value(1));
        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("username", "anna").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.runs.length()").value(0));
    }

    @Test
    void migratedScheduledRunRemainsAutomationAndIsExcludedFromMemberDetails() throws Exception {
        // Migration 068 backfilled old scheduled runs as RUN_CONSOLE; schedule_id remains authoritative.
        var run = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        run.setScheduleId(UUID.randomUUID());
        run.setCreatedBy("system");
        runRepository.save(run);
        mockMvc.perform(get("/api/analytics/teams").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful").value(1))
                .andExpect(jsonPath("$.data.summary.active_members").value(0))
                .andExpect(jsonPath("$.data.teams[0].automation.successful").value(1))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'system')]").isEmpty());
        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("project_id", project.getId().toString()).param("username", "system")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.runs").isEmpty());
    }

    @Test
    void medianAndMemberDetailsPreserveUnroundedDurations() throws Exception {
        var first = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        first.setStartedAt(first.getFinishedAt().minusSeconds(61));
        runRepository.save(first);
        var second = saveRun(RunStatus.COMPLETED, end.minusSeconds(120), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        second.setStartedAt(second.getFinishedAt().minusSeconds(64));
        runRepository.save(second);
        mockMvc.perform(get("/api/analytics/teams").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.median_duration_minutes").value(org.hamcrest.Matchers.closeTo(62.5 / 60, 1e-10)))
                .andExpect(jsonPath("$.data.teams[0].metrics.median_duration_minutes").value(org.hamcrest.Matchers.closeTo(62.5 / 60, 1e-10)))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.median_duration_minutes")
                        .value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.closeTo(62.5 / 60, 1e-10))));
        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("project_id", project.getId().toString()).param("username", "anna")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[0].duration_minutes").value(org.hamcrest.Matchers.closeTo(61.0 / 60, 1e-10)))
                .andExpect(jsonPath("$.data.runs[1].duration_minutes").value(org.hamcrest.Matchers.closeTo(64.0 / 60, 1e-10)));
    }

    @Test
    void exposesExactAiAndHumanTimingAndCoverageWithoutGuessingOpenIntervals() throws Exception {
        var complete = saveRun(RunStatus.COMPLETED, end.minusSeconds(60), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        var partial = saveRun(RunStatus.CANCELLED, end.minusSeconds(120), false, RunLaunchSource.RUN_CONSOLE, "flow@1");
        saveNodeInterval(complete.getId(), "ai", complete.getFinishedAt().minusSeconds(180), complete.getFinishedAt().minusSeconds(60));
        saveNodeInterval(complete.getId(), "AI", complete.getFinishedAt().minusSeconds(60), complete.getFinishedAt());
        saveNodeInterval(complete.getId(), "command", complete.getFinishedAt().minusSeconds(600), complete.getFinishedAt());
        saveNodeInterval(partial.getId(), "ai", partial.getFinishedAt().minusSeconds(60), partial.getFinishedAt());
        saveNodeInterval(partial.getId(), "ai", partial.getFinishedAt().minusSeconds(30), null);
        saveGateInterval(complete.getId(), GateKind.HUMAN_INPUT, complete.getFinishedAt().minusSeconds(180), complete.getFinishedAt().minusSeconds(60));
        saveGateInterval(complete.getId(), GateKind.HUMAN_APPROVAL, complete.getFinishedAt().minusSeconds(60), complete.getFinishedAt());
        saveGateInterval(partial.getId(), GateKind.HUMAN_INPUT, partial.getFinishedAt().minusSeconds(30), null);

        mockMvc.perform(get("/api/analytics/teams").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.average_ai_execution_minutes").value(org.hamcrest.Matchers.closeTo(4.0 / 3, 1e-10)))
                .andExpect(jsonPath("$.data.summary.ai_timing_coverage").value(3))
                .andExpect(jsonPath("$.data.summary.ai_node_count").value(4))
                .andExpect(jsonPath("$.data.summary.p90_average_human_wait_minutes").value(1.5))
                .andExpect(jsonPath("$.data.summary.average_human_wait_minutes").value(1.5))
                .andExpect(jsonPath("$.data.summary.human_wait_timing_coverage").value(2))
                .andExpect(jsonPath("$.data.summary.human_gate_count").value(3))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.ai_node_count")
                        .value(org.hamcrest.Matchers.contains(4)))
                .andExpect(jsonPath("$.data.teams[0].members[?(@.username == 'anna')].metrics.human_gate_count")
                        .value(org.hamcrest.Matchers.contains(3)));

        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("project_id", project.getId().toString()).param("username", "anna")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[0].ai_execution_minutes").value(3.0))
                .andExpect(jsonPath("$.data.runs[0].average_ai_execution_minutes").value(1.5))
                .andExpect(jsonPath("$.data.runs[0].ai_execution_complete").value(true))
                .andExpect(jsonPath("$.data.runs[0].human_wait_minutes").value(3.0))
                .andExpect(jsonPath("$.data.runs[0].human_wait_complete").value(true))
                .andExpect(jsonPath("$.data.runs[1].ai_execution_minutes").value(1.0))
                .andExpect(jsonPath("$.data.runs[1].ai_execution_complete").value(false))
                .andExpect(jsonPath("$.data.runs[1].human_wait_minutes").value(0.0))
                .andExpect(jsonPath("$.data.runs[1].human_wait_complete").value(false));
    }

    private void saveNodeInterval(UUID runId, String kind, Instant startedAt, Instant finishedAt) {
        jdbcTemplate.update("insert into node_executions (id, run_id, node_id, node_kind, attempt_no, status, started_at, finished_at, resource_version) values (?, ?, ?, ?, 1, ?, ?, ?, 0)",
                UUID.randomUUID(), runId, "node-" + UUID.randomUUID(), kind,
                finishedAt == null ? NodeExecutionStatus.RUNNING.name() : NodeExecutionStatus.SUCCEEDED.name(), startedAt, finishedAt);
    }

    private void saveGateInterval(UUID runId, GateKind kind, Instant openedAt, Instant closedAt) {
        jdbcTemplate.update("insert into gate_instances (id, run_id, node_execution_id, node_id, gate_kind, status, opened_at, closed_at, resource_version) values (?, ?, ?, ?, ?, ?, ?, ?, 0)",
                UUID.randomUUID(), runId, UUID.randomUUID(), "gate-" + UUID.randomUUID(), kind.name(),
                closedAt == null ? GateStatus.AWAITING_INPUT.name() : GateStatus.SUBMITTED.name(), openedAt, closedAt);
    }

    private RunEntity saveRun(RunStatus status, Instant finished, boolean debug, RunLaunchSource source, String flow) {
        return saveRun(project, "anna", status, finished, debug, source, flow);
    }

    private RunEntity saveRun(Project selectedProject, String username, RunStatus status, Instant finished, boolean debug,
                              RunLaunchSource source, String flow) {
        var run = RunEntity.builder().id(UUID.randomUUID()).projectId(selectedProject.getId()).targetBranch("main")
                .flowCanonicalName(flow).flowSnapshotJson("{\"nodes\":[]}").status(status).currentNodeId("done")
                .featureRequest("Analytics test").environmentJson("{}").createdBy(username)
                .createdAt(finished.minusSeconds(120)).startedAt(finished.minusSeconds(60)).finishedAt(finished)
                .launchSource(source).debugMode(debug).build();
        persistOwnedRunFixture(run);
        return runRepository.save(run);
    }
}
