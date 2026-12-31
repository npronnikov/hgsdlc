package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.adapters.plugin.agent.acp.StubAcpRuntimeAdapter;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = {HgdSdlcApplication.class, ExternalRuntimeControllerTest.AgentStubs.class})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ExternalRuntimeControllerTest extends RuntimeIntegrationTestBase {
    @Value("${hgsdlc.worker.workspace-root}")
    private Path workerWorkspace;

    @Autowired
    private CodingAgentModelCatalogPort modelCatalog;

    @Autowired private ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase keys;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(workerWorkspace, repoUrl);
        awaitWorkerSettingsApplied("worker_solo");
        await().atMost(Duration.ofSeconds(10)).ignoreException(RunModelException.class).untilAsserted(() ->
                assertThat(modelCatalog.loadModels("codex")).extracting(AcpModelInfo::modelId).contains("test-model"));
        token = loginFresh("admin", "admin");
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
        Assertions.assertEquals(1, json.path("data").size());
        UUID runId = UUID.fromString(json.path("data").path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals("system", run.getCreatedBy());
        var keyId = jdbcTemplate.queryForObject("SELECT api_key_id FROM runs WHERE id = ?", UUID.class, runId);
        Assertions.assertNotNull(keyId);
        var created = jdbcTemplate.queryForMap(
                "SELECT actor_id, actor_type FROM audit_events WHERE run_id = ? AND event_type = 'run_created'", runId);
        Assertions.assertEquals(keyId.toString(), created.get("actor_id").toString());
        Assertions.assertEquals("SYSTEM", created.get("actor_type").toString());
        Assertions.assertTrue(run.getEnvironmentJson() != null && run.getEnvironmentJson().contains("ticket"));
        Assertions.assertEquals("external_api", run.getLaunchSource().apiValue());
        Assertions.assertEquals("worker_solo", jdbcTemplate.queryForObject(
                "SELECT worker_id FROM runs WHERE id = ?", String.class, runId));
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
    void launchRunWithExternalGateBindsSelectedProjectAdapter() throws Exception {
        var flow = createPublishedFlow("external-gate-api-flow", externalGateFlowYaml(), "gate-step");
        String apiKey = createApiKeyForProject(project.getId());
        for (String adapterId : java.util.List.of("jenkins@first", "jenkins@selected")) {
            jdbcTemplate.update("""
                    INSERT INTO external_adapter_config (
                        id, project_id, provider_type, display_name, config_yaml, config_sha256,
                        secret_ref, status, created_at, updated_at
                    ) VALUES (?, ?, 'jenkins', ?, ?, 'test-sha', 'test-secret', 'ACTIVE', ?, ?)
                    """, adapterId, project.getId(), adapterId,
                    "connection:\n  baseUrl: http://127.0.0.1:1\n  username: test\njob:\n  path: test\n",
                    Instant.now(), Instant.now());
        }

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "External gate API run",
                "publish_mode", "local",
                "external_gate_bindings", Map.of("gate-step", "jenkins@selected")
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
                .path("data").path("run_id").asText());
        Assertions.assertEquals("external_api", runRepository.findById(runId).orElseThrow()
                .getLaunchSource().apiValue());
        var bindings = jdbcTemplate.queryForList("""
                SELECT node_id, adapter_id, binding_source
                FROM run_external_gate_binding WHERE run_id = ?
                """, runId);
        Assertions.assertEquals(1, bindings.size());
        Assertions.assertEquals("gate-step", bindings.getFirst().get("NODE_ID"));
        Assertions.assertEquals("jenkins@selected", bindings.getFirst().get("ADAPTER_ID"));
        Assertions.assertEquals("USER_SELECTED", bindings.getFirst().get("BINDING_SOURCE"));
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
        String apiKey = createApiKeyForProject(createProject(projectRepoUrl(project)).getId());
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

    @Test
    void systemDeniedBeforeBodyOrEntityLookupAndSessionCannotActAsKey() throws Exception {
        String auth = "ApiKey " + createApiKeyForProject(project.getId());
        String prefix = "/api/external/v1";
        for (String path : List.of("/projects", "/flows", "/runs/" + UUID.randomUUID() + "/events",
                "/gates/" + UUID.randomUUID(), "/future")) {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(prefix + path)
                    .header("Authorization", auth)).andExpect(status().isForbidden());
        }
        mockMvc.perform(post(prefix + "/gates/" + UUID.randomUUID() + "/approve")
                .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(prefix + "/runs/launch").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/settings/api-keys")
                .header("Authorization", auth)).andExpect(status().isForbidden());
    }

    @Test
    void userLaunchAttributesTheRunToTheChosenAccount() throws Exception {
        var user = userRepository.findByUsername("admin").orElseThrow();
        var key = keys.createApiKey("review-key", Instant.now().plusSeconds(120),
                java.util.Set.of(project.getId().toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, user.getId()));
        var flow = createPublishedFlow("user-projection", aiEnvFlowYaml("user-projection"), "ai-step");
        var body = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Inspect attribution",
                "env", Map.of("ticket", "ABC-1", "team", "core")));
        UUID launched = null;
        UUID operation = UUID.randomUUID();
        for (int attempt = 0; attempt < 2; attempt++) {
            var response = mockMvc.perform(post("/api/external/v1/runs/launch")
                            .header("Authorization", "ApiKey " + key.plaintext())
                            .header("Idempotency-Key", operation.toString())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.flow_canonical_name").value(flow.getCanonicalName()))
                    .andReturn();
            var data = objectMapper.readTree(response.getResponse().getContentAsByteArray()).path("data");
            var runId = UUID.fromString(data.path("run_id").asText());
            if (launched != null) Assertions.assertEquals(launched, runId);
            launched = runId;
            Assertions.assertEquals(user.getUsername(), runRepository.findById(runId).orElseThrow().getCreatedBy());
            Assertions.assertEquals(key.key().getId(), jdbcTemplate.queryForObject(
                    "SELECT api_key_id FROM runs WHERE id = ?", UUID.class, runId));
            var event = jdbcTemplate.queryForMap(
                    "SELECT actor_id, actor_type, payload_json FROM audit_events WHERE run_id = ? AND event_type = 'run_created'", runId);
            Assertions.assertEquals(user.getId().toString(), event.get("actor_id").toString());
            Assertions.assertEquals("HUMAN", event.get("actor_type").toString());
            var payload = objectMapper.readTree(event.get("payload_json").toString());
            Assertions.assertEquals("review-key", payload.path("api_key_name").asText());
            Assertions.assertEquals("issuer", payload.path("api_key_created_by").asText());
            Assertions.assertEquals(key.key().getId().toString(), payload.path("api_key_id").asText());
        }
        keys.revokeApiKey(key.key().getId());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/runs/" + launched)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created_by").value(user.getUsername() + " через review-key"));
    }

    private String createApiKeyForProject(UUID projectId) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "name", "runtime-external-test",
                "expires_at", Instant.now().plus(Duration.ofDays(1)).toString(),
                "key_type", "SYSTEM",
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

    static String aiEnvFlowYaml(String flowId) {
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

    @TestConfiguration(proxyBeanMethods = false)
    static class AgentStubs {
        @Bean
        AcpModelCatalogProbe modelProbe() {
            return codingAgent -> List.of(new AcpModelInfo("test-model", "Test Model", null));
        }

        @Bean
        @Primary
        AcpRuntimePort acpRuntime() {
            return new StubAcpRuntimeAdapter();
        }
    }

    private String externalGateFlowYaml() {
        return """
                id: external-gate-api-flow
                version: "1.0"
                canonical_name: external-gate-api-flow@1.0
                title: External Gate API Flow
                description: External API gate binding test
                status: published
                start_node_id: gate-step
                failure_node_id: complete
                nodes:
                  - id: gate-step
                    title: External Gate
                    type: external_gate
                    execution_context: []
                    adapter:
                      type: jenkins
                    on_success:
                      transition: complete
                    on_rework:
                      transition: complete
                      max_loop_count: 1
                      keep_changes: true
                      session_policy: resume_previous_session
                    on_timeout:
                      transition: complete
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
    }
}
