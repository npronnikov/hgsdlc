package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleJpaRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class RunScheduleControllerTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RunScheduleJpaRepository runScheduleRepository;

    @Value("${hgsdlc.worker.workspace-root}")
    private Path workerWorkspace;

    private String token;
    private Project project;
    private FlowVersion flow;

    @BeforeEach
    void setUp() throws Exception {
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(workerWorkspace, repoUrl);
        awaitWorkerSettingsApplied("worker_solo");
        token = loginFresh("test", "test");
        project = createProject(repoUrl);
        String flowId = "schedule-flow-" + UUID.randomUUID();
        flow = createPublishedFlow(flowId, terminalOnlyFlowYaml(flowId), "complete");
    }

    @Test
    void createScheduleReturnsCreated() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Scheduled launch",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "gate_mode", "require_all_gates",
                "cron_expr", "0 */30 * * * *",
                "timezone", "UTC",
                "overlap_strategy", "skip"
        ));

        var result = mockMvc.perform(post("/api/run-schedules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.flow_canonical_name").value(flow.getCanonicalName()))
                .andExpect(jsonPath("$.data.status").value("active"))
                .andExpect(jsonPath("$.data.pr_commit_strategy").doesNotExist())
                .andReturn();

        JsonNode payload = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        UUID scheduleId = UUID.fromString(payload.path("id").asText());
        Assertions.assertTrue(runScheduleRepository.findById(scheduleId).isPresent());
    }

    @Test
    void createScheduleRejectsNullExternalGateBindingWithBadRequest() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("project_id", project.getId());
        request.put("flow_canonical_name", flow.getCanonicalName());
        request.put("feature_request", "Scheduled launch");
        request.put("ai_session_mode", "isolated_attempt_sessions");
        request.put("publish_mode", "local");
        request.put("cron_expr", "0 */30 * * * *");
        request.put("timezone", "UTC");
        request.put("overlap_strategy", "skip");
        request.put("external_gate_bindings", java.util.Collections.singletonMap("gate", null));

        mockMvc.perform(post("/api/run-schedules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
    }

    @Test
    void createSchedulePersistsRepositorySelectionFields() throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("project_id", project.getId());
        request.put("target_branch", "main");
        request.put("flow_canonical_name", flow.getCanonicalName());
        request.put("feature_request", "Scheduled multirepo launch");
        request.put("ai_session_mode", "isolated_attempt_sessions");
        request.put("publish_mode", "local");
        request.put("gate_mode", "require_all_gates");
        request.put("cron_expr", "0 */30 * * * *");
        request.put("timezone", "UTC");
        request.put("overlap_strategy", "skip");
        request.put("repository_aliases", java.util.List.of("main", "api"));
        request.put("repository_alias_mapping", Map.of("backend", "api"));
        request.put("flow_repository_alias", "api");
        request.put("repository_branch_overrides", Map.of("api", "release/api"));
        String body = objectMapper.writeValueAsString(request);

        var result = mockMvc.perform(post("/api/run-schedules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.repository_aliases[0]").value("main"))
                .andExpect(jsonPath("$.data.repository_aliases[1]").value("api"))
                .andExpect(jsonPath("$.data.repository_alias_mapping.backend").value("api"))
                .andExpect(jsonPath("$.data.flow_repository_alias").value("api"))
                .andExpect(jsonPath("$.data.repository_branch_overrides.api").value("release/api"))
                .andReturn();

        UUID scheduleId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("id")
                .asText());
        var saved = runScheduleRepository.findById(scheduleId).orElseThrow();
        Assertions.assertTrue(saved.getRepositoryAliasesJson().contains("api"));
        Assertions.assertTrue(saved.getRepositoryAliasMappingJson().contains("backend"));
        Assertions.assertEquals("api", saved.getFlowRepositoryAlias());
        Assertions.assertTrue(saved.getRepositoryBranchOverridesJson().contains("release/api"));
    }

    @Test
    void deleteScheduleReturnsNoContent() throws Exception {
        UUID scheduleId = createSchedule();

        mockMvc.perform(delete("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        Assertions.assertTrue(runScheduleRepository.findById(scheduleId).isEmpty());
    }

    @Test
    void updateScheduleReturnsUpdatedEntity() throws Exception {
        UUID scheduleId = createSchedule();
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "release/1.0",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Updated schedule launch",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "branch",
                "gate_mode", "require_po_gates_only",
                "cron_expr", "0 10 22 * * *",
                "timezone", "Europe/Moscow",
                "overlap_strategy", "queue_one"
        ));

        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(scheduleId.toString()))
                .andExpect(jsonPath("$.data.target_branch").value("release/1.0"))
                .andExpect(jsonPath("$.data.feature_request").value("Updated schedule launch"))
                .andExpect(jsonPath("$.data.gate_mode").value("require_po_gates_only"))
                .andExpect(jsonPath("$.data.cron_expr").value("0 10 22 * * *"))
                .andExpect(jsonPath("$.data.pr_commit_strategy").doesNotExist())
                .andExpect(jsonPath("$.data.overlap_strategy").value("queue_one"));
    }

    @Test
    void triggerScheduleReturnsAndPersistsFailureReason() throws Exception {
        UUID scheduleId = createSchedule();
        jdbcTemplate.update("UPDATE projects SET status = 'ARCHIVED' WHERE id = ?", project.getId());
        String reason = "Project is archived and cannot be launched: " + project.getId();

        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.last_run_status").isEmpty())
                .andExpect(jsonPath("$.data.last_launch_error_code").value("SCHEDULE_RUN_CREATE_FAILED"))
                .andExpect(jsonPath("$.data.last_launch_error_message").value(reason));

        Assertions.assertEquals(reason, runScheduleRepository.findById(scheduleId).orElseThrow().getLastLaunchErrorMessage());
    }

    @Test
    void triggerScheduleUpdatesLastRunStatusAfterRunCompletion() throws Exception {
        UUID scheduleId = createSchedule();

        var triggerResult = mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.last_run_id").isString())
                .andExpect(jsonPath("$.data.pr_commit_strategy").doesNotExist())
                .andReturn();

        JsonNode payload = objectMapper.readTree(triggerResult.getResponse().getContentAsString()).path("data");
        UUID runId = UUID.fromString(payload.path("last_run_id").asText());
        Assertions.assertEquals("worker_solo", jdbcTemplate.queryForObject(
                "SELECT worker_id FROM runs WHERE id = ?", String.class, runId));
        RunEntity terminalRun = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED, RunStatus.FAILED);

        var schedule = runScheduleRepository.findById(scheduleId).orElseThrow();
        Assertions.assertEquals(
                terminalRun.getStatus().name().toLowerCase(),
                schedule.getLastRunStatus()
        );
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"0 0 0 31 2 *", "oversized"})
    void invalidCronReturns400WithoutChangingStoredConfiguration(String cron) throws Exception {
        UUID id = createSchedule();
        var before = runScheduleRepository.findById(id).orElseThrow();
        if (cron.equals("oversized")) cron = "0,".repeat(65) + "0 * * * * *";
        var body = new LinkedHashMap<String, Object>();
        body.put("project_id", project.getId());
        body.put("flow_canonical_name", flow.getCanonicalName());
        body.put("feature_request", "Changed request");
        body.put("target_branch", "main");
        body.put("ai_session_mode", "isolated_attempt_sessions");
        body.put("publish_mode", "local");
        body.put("cron_expr", cron);
        body.put("timezone", "UTC");
        body.put("overlap_strategy", "skip");
        mockMvc.perform(patch("/api/run-schedules/" + id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.containsString("cron_expr")));
        var after = runScheduleRepository.findById(id).orElseThrow();
        Assertions.assertEquals(before.getFeatureRequest(), after.getFeatureRequest());
        Assertions.assertEquals(before.getNextFireAt(), after.getNextFireAt());
        Assertions.assertEquals(before.getResourceVersion(), after.getResourceVersion());
    }

    private UUID createSchedule() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Scheduled launch",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "gate_mode", "require_all_gates",
                "cron_expr", "0 */30 * * * *",
                "timezone", "UTC",
                "overlap_strategy", "skip"
        ));
        var result = mockMvc.perform(post("/api/run-schedules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("id")
                .asText());
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Schedule controller flow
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
