package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Журнал действий на границе запусков, профилей запуска, расписаний и проектов: запрос идёт через
 * настоящий конвейер (перехватчики, advice, контроллер, транзакции), событие читается из таблицы.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunsSchedulesProjectsJournalIntegrationTest extends RuntimeIntegrationTestBase {

    private static final Duration AWAIT = Duration.ofSeconds(8);
    private static final String FLOW_ID = "journal-runs-flow";

    @Autowired
    private UserActivityRepository activityRepository;

    private String token;
    private Project project;
    private FlowVersion flow;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
        flow = createPublishedFlow(FLOW_ID, terminalOnlyFlowYaml(FLOW_ID), "complete");
    }

    @Test
    void runCreatedInsideProjectIsJournaledWithItsIdAndName() throws Exception {
        for (String route : List.of("/api/runs", "/api/projects/" + project.getId() + "/runs")) {
            String runId = createRun(route);

            UserActivityEventEntity event = await(UserActivityType.USER_MUTATION,
                    candidate -> runId.equals(candidate.getEntityId()));
            assertThat(event.getAction()).isEqualTo(route.equals("/api/runs") ? "runs.create" : "projects.runs");
            assertThat(event.getEntityType()).isEqualTo("run");
            assertThat(event.getEntityTitleSnapshot()).isEqualTo(flow.getCanonicalName());
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            assertThat(event.getUserId()).isEqualTo("test");
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        }
    }

    private String createRun(String route) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (route.equals("/api/runs")) {
            payload.put("project_id", project.getId());
        }
        payload.put("flow_canonical_name", flow.getCanonicalName());
        payload.put("feature_request", "Journal me");
        payload.put("ai_session_mode", "isolated_attempt_sessions");
        payload.put("publish_mode", "local");
        return objectMapper.readTree(mockMvc.perform(post(route)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .path("data").path("run_id").asText();
    }

    @Test
    void launchProfileUpdateIsJournaledWithBeforeAndAfterState() throws Exception {
        JsonNode created = saveProfile("night-build", "require_all_gates", null);

        saveProfile("night-build", "require_po_gates_only", created.path("resource_version").asLong());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())
                        && details(candidate).has("changes"));
        JsonNode changes = details(event).path("changes");
        assertThat(changes.path("gate_mode").path("old").asText()).isEqualTo("require_all_gates");
        assertThat(changes.path("gate_mode").path("new").asText()).isEqualTo("require_po_gates_only");
        assertThat(details(event).has("created")).isFalse();
    }

    @Test
    void profileUpdateThatRevokesProductOwnerAccessShowsItInTheDiff() throws Exception {
        JsonNode created = saveProfile("shared-profile", "require_all_gates", null);
        mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), UUID.fromString(created.path("id").asText()))
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", true,
                                "product_owner_repository_alias", "main",
                                "expected_resource_version", created.path("resource_version").asLong()))))
                .andExpect(status().isOk());

        saveProfile("shared-profile", "require_all_gates", created.path("resource_version").asLong() + 1);

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())
                        && details(candidate).has("changes"));
        JsonNode changes = details(event).path("changes");
        assertThat(changes.path("shared_with_product_owner").path("old").asBoolean()).isTrue();
        assertThat(changes.path("shared_with_product_owner").path("new").asBoolean()).isFalse();
        assertThat(changes.path("product_owner_repository_alias").path("old").asText()).isEqualTo("main");
        assertThat(changes.path("product_owner_repository_alias").path("new").isNull()).isTrue();
    }

    @Test
    void publicationDecisionWithoutBodyIsJournaled() throws Exception {
        mockMvc.perform(post("/api/publications/flows/{flowId}/versions/{version}/approve", "missing-flow", "1.0")
                        .header("Authorization", "Bearer " + loginAsAdmin()))
                .andExpect(status().is4xxClientError());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION,
                candidate -> "publications.flows.versions.approve".equals(candidate.getAction()));
        assertThat(details(event).path("decision").asText()).isEqualTo("approve");
        assertThat(details(event).path("kind").asText()).isEqualTo("flow");
        assertThat(details(event).path("version").asText()).isEqualTo("1.0");
    }

    @Test
    void triggerOfPausedScheduleIsJournaledAsRejected() throws Exception {
        UUID scheduleId = createSchedule();
        mockMvc.perform(post("/api/run-schedules/{scheduleId}/pause", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId()));
        assertThat(event.getEntityType()).isEqualTo("run_schedule");
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getErrorCode()).isEqualTo("ValidationException");
        assertThat(event.getErrorMessage()).isEqualTo("Schedule is paused");
        assertThat(event.getProjectId()).isEqualTo(project.getId());
    }

    @Test
    void triggerThatCreatedNoRunIsJournaledAsFailed() throws Exception {
        UUID scheduleId = createSchedule();
        jdbcTemplate.update("UPDATE projects SET status = 'ARCHIVED' WHERE id = ?", project.getId());

        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.last_run_id").isEmpty());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId()));
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getErrorCode()).isEqualTo("SCHEDULE_RUN_CREATE_FAILED");
        assertThat(event.getUserId()).isEqualTo("test");
        assertThat(event.getProjectId()).isEqualTo(project.getId());
    }

    @Test
    void deletedScheduleKeepsItsProjectInTheEvent() throws Exception {
        UUID scheduleId = createSchedule();

        mockMvc.perform(delete("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.delete".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId()));
        assertThat(event.getProjectId()).isEqualTo(project.getId());
        assertThat(details(event).path("deleted").asBoolean()).isTrue();
    }

    @Test
    void projectRepositoriesAndPublicationTemplatesArePartOfTheDiff() throws Exception {
        String admin = loginAsAdmin();
        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("name", "Journal Provider " + UUID.randomUUID());
        provider.put("scm_provider", "github");
        provider.put("api_base_url", "https://api.example.com");
        provider.put("username", "git-bot");
        provider.put("api_token", "secret-token");
        String providerId = objectMapper.readTree(mockMvc.perform(post("/api/settings/scm-providers")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(provider)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .path("data").path("id").asText();
        String projectId = objectMapper.readTree(mockMvc.perform(post("/api/projects")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Journal Diff Project",
                                "scm_provider_id", providerId,
                                "repositories", List.of(Map.of(
                                        "alias", "main",
                                        "repo_url", "https://example.com/journal-diff.git",
                                        "default_branch", "main"))))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("data").path("id").asText();

        mockMvc.perform(put("/api/projects/{projectId}/publication-templates", projectId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publish_commit_message_template", "Commit ${run.id}",
                                "publish_pr_title_template", "Title ${run.id}",
                                "publish_pr_body_template", "Body ${run.feature_request}",
                                "human_approval_commit_message_template", "Approve ${gate.id}",
                                "takeover_snapshot_commit_message_template", "Takeover ${gate.id}",
                                "failure_snapshot_commit_message_template", "Failure ${run.id}"))))
                .andExpect(status().isOk());

        UserActivityEventEntity templates = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.publication_templates".equals(candidate.getAction())
                        && projectId.equals(candidate.getEntityId()));
        JsonNode templateChanges = details(templates).path("changes");
        assertThat(templateChanges.path("publication_template.publish_pr_title_chars").path("old").isNull()).isTrue();
        assertThat(templateChanges.path("publication_template.publish_pr_title_chars").path("new").asInt())
                .isEqualTo("Title ${run.id}".length());
        assertThat(details(templates).toString()).doesNotContain("${run.id}");

        Map<String, Object> repositoryUpdate = new LinkedHashMap<>();
        repositoryUpdate.put("resource_version", projectResourceVersion(projectId));
        repositoryUpdate.put("repositories", List.of(
                Map.of("alias", "main", "repo_url", "https://example.com/journal-diff.git",
                        "default_branch", "develop"),
                Map.of("alias", "docs", "repo_url", "https://example.com/journal-docs.git",
                        "default_branch", "main")));

        mockMvc.perform(patch("/api/projects/{projectId}", projectId)
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(repositoryUpdate)))
                .andExpect(status().isOk());

        UserActivityEventEntity repositories = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.update".equals(candidate.getAction())
                        && projectId.equals(candidate.getEntityId())
                        && details(candidate).path("changes").has("repository_branch.docs"));
        JsonNode changes = details(repositories).path("changes");
        assertThat(changes.path("repository_branch.main").path("old").asText()).isEqualTo("main");
        assertThat(changes.path("repository_branch.main").path("new").asText()).isEqualTo("develop");
        assertThat(changes.path("repository_url.docs").path("new").asText())
                .isEqualTo("https://example.com/journal-docs.git");
    }

    // ---------- helpers ----------

    private long projectResourceVersion(String projectId) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/projects/{projectId}", projectId)
                        .header("Authorization", "Bearer " + loginAsAdmin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("data").path("resource_version").asLong();
    }

    private JsonNode saveProfile(String name, String gateMode, Long expectedResourceVersion) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("flow_canonical_name", flow.getCanonicalName());
        payload.put("flow_repository_alias", "main");
        payload.put("publish_mode", "local");
        payload.put("gate_mode", gateMode);
        payload.put("external_gate_bindings", Map.of());
        if (expectedResourceVersion != null) {
            payload.put("expected_resource_version", expectedResourceVersion);
        }
        String body = mockMvc.perform(put("/api/projects/{projectId}/launch-profiles", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    private UUID createSchedule() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Scheduled launch",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "cron_expr", "0 */30 * * * *",
                "timezone", "UTC",
                "overlap_strategy", "skip"
        ));
        MvcResult result = mockMvc.perform(post("/api/run-schedules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
    }

    private JsonNode details(UserActivityEventEntity event) {
        try {
            return objectMapper.readTree(event.getDetailsJson());
        } catch (Exception unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity await(UserActivityType type, Predicate<UserActivityEventEntity> criteria)
            throws InterruptedException {
        long deadline = System.nanoTime() + AWAIT.toNanos();
        List<UserActivityEventEntity> seen = List.of();
        while (System.nanoTime() < deadline) {
            seen = eventsOf(type);
            for (UserActivityEventEntity event : seen) {
                if (criteria.test(event)) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no " + type + " event within " + AWAIT + "; found "
                + seen.stream().map(event -> event.getAction() + "/" + event.getEntityType() + "/"
                        + event.getEntityId()).toList());
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Journal flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
