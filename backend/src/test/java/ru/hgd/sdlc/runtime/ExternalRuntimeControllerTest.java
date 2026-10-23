package ru.hgd.sdlc.runtime;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class ExternalRuntimeControllerTest extends RuntimeIntegrationTestBase {
    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsAdmin();
        project = createProject(repoUrl);
    }

    @Test
    void launchRunWithEnvCreatesRun() throws Exception {
        var flow = createPublishedFlow("external-env-flow", aiEnvFlowYaml("external-env-flow"), "ai-step");
        String apiKey = createApiKeyForProject(project.getId());

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "External env run",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1", "team", "core")
        ));

        MvcResult result = mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID runId = UUID.fromString(json.path("data").path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertTrue(run.getEnvironmentJson() != null && run.getEnvironmentJson().contains("ticket"));
        Assertions.assertEquals("external_api", run.getLaunchSource().apiValue());
    }

    @Test
    void launchRunAcceptsRepositorySelectionFields() throws Exception {
        var flow = createPublishedFlow("external-multirepo-flow", aiEnvFlowYaml("external-multirepo-flow"), "ai-step");
        String apiKey = createApiKeyForProject(project.getId());
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
                """,
                UUID.randomUUID(),
                project.getId(),
                projectRepoUrl(project),
                Instant.now(),
                Instant.now()
        );

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "External multirepo run",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1", "team", "core"),
                "repository_aliases", java.util.List.of("api"),
                "flow_repository_alias", "api",
                "repository_branch_overrides", Map.of("api", "release/api")
        ));

        MvcResult result = mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        var rows = jdbcTemplate.queryForList(
                "SELECT alias, target_branch FROM run_repositories WHERE run_id = ?",
                runId
        );
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals("api", rows.getFirst().get("ALIAS"));
        Assertions.assertEquals("release/api", rows.getFirst().get("TARGET_BRANCH"));
    }

    @Test
    void launchRunMissingRequiredEnvReturnsBadRequest() throws Exception {
        var flow = createPublishedFlow("external-env-missing-flow", aiEnvFlowYaml("external-env-missing-flow"), "ai-step");
        String apiKey = createApiKeyForProject(project.getId());

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "External env missing run",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1")
        ));

        mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(containsString("Missing env variables: team")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"squash\"", "null"})
    void launchRunRejectsRemovedStrategy(String value) throws Exception {
        String apiKey = createApiKeyForProject(project.getId());
        int before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM runs", Integer.class);
        String body = """
                {"project_id":"%s","flow_canonical_name":"test@1.0","pr_commit_strategy":%s}
                """.formatted(project.getId(), value);

        mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Unsupported request field: pr_commit_strategy"));
        Assertions.assertEquals(before, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM runs", Integer.class));
    }

    @Test
    void launchRunRejectsOtherUnknownFieldWithSameError() throws Exception {
        String apiKey = createApiKeyForProject(project.getId());
        int before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM runs", Integer.class);
        String body = """
                {"project_id":"%s","flow_canonical_name":"test@1.0","unknown_field":null}
                """.formatted(project.getId());

        mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Unsupported request field: unknown_field"));
        Assertions.assertEquals(before, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM runs", Integer.class));
    }

    @Test
    void launchRunMalformedJsonKeepsGenericError() throws Exception {
        String apiKey = createApiKeyForProject(project.getId());

        mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value("Malformed request body or parameter"));
    }

    // 403 проходит через GlobalExceptionHandler: конверт ApiError такой же, как у 400 этого
    // эндпоинта — локальный обработчик отдавал плоский {"error":"..."} и ломал единообразие
    @Test
    void launchRunForbiddenUsesCommonErrorEnvelope() throws Exception {
        String apiKey = createApiKeyForProject(UUID.randomUUID());
        String body = """
                {"project_id":"%s","flow_canonical_name":"test@1.0"}
                """.formatted(project.getId());

        mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"))
                .andExpect(jsonPath("$.error.message").value(containsString("not authorized for project")));
    }

    private String createApiKeyForProject(UUID projectId) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "name", "runtime-external-test",
                "expires_at", Instant.now().plus(Duration.ofDays(1)).toString(),
                "allowed_project_ids", java.util.Set.of(projectId.toString())
        ));

        MvcResult result = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        String fromData = root.path("data").path("api_key").asText(null);
        if (fromData == null || fromData.isBlank()) {
            fromData = root.path("data").path("plaintext").asText(null);
        }
        String direct = root.path("plaintext").asText(null);
        String plaintext = fromData != null && !fromData.isBlank() ? fromData : direct;
        if (plaintext == null || plaintext.isBlank()) {
            throw new IllegalStateException("API key plaintext is missing in response");
        }
        return plaintext;
    }

    private String aiEnvFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: External Env Flow
                description: External API env validation flow
                status: published
                start_node_id: ai-step
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Handle ${env.ticket} for ${env["team"]}.
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
