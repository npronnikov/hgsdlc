package ru.hgd.sdlc.adapters.rest.analytics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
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
        mockMvc.perform(get("/api/analytics/teams").param("period", "7d").param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.successful").value(2))
                .andExpect(jsonPath("$.data.summary.failed").value(2))
                .andExpect(jsonPath("$.data.summary.cancelled").value(1))
                .andExpect(jsonPath("$.data.summary.success_rate").value(50.0))
                .andExpect(jsonPath("$.data.summary.previous_successful").value(1));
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
                .andExpect(jsonPath("$.data.summary.average_ai_execution_minutes").value(3.0))
                .andExpect(jsonPath("$.data.summary.ai_timing_coverage").value(1))
                .andExpect(jsonPath("$.data.summary.average_human_wait_minutes").value(3.0))
                .andExpect(jsonPath("$.data.summary.human_wait_timing_coverage").value(1));

        mockMvc.perform(get("/api/analytics/members/runs").param("team_id", project.getTeamId().toString())
                        .param("project_id", project.getId().toString()).param("username", "anna")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runs[0].ai_execution_minutes").value(3.0))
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
        return runRepository.save(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId()).targetBranch("main")
                .flowCanonicalName(flow).flowSnapshotJson("{\"nodes\":[]}").status(status).currentNodeId("done")
                .featureRequest("Analytics test").environmentJson("{}").createdBy("anna")
                .createdAt(finished.minusSeconds(120)).startedAt(finished.minusSeconds(60)).finishedAt(finished)
                .launchSource(source).debugMode(debug).build());
    }
}
