package ru.hgd.sdlc.runtime;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RunModelPreflightControllerTest.ModelPreflightCatalogConfig.class)
class RunModelPreflightControllerTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ControllableCodingAgentModelCatalogPort catalogPort;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        configureRuntime(tempDir.resolve("workspace"), remoteRepo.toUri().toString());
        catalogPort.reset();
        token = loginAsTestUser();
        project = createProject(remoteRepo.toUri().toString());
    }

    @Test
    void modelPreflightReturnsCatalogAndWouldBeReplacements() throws Exception {
        FlowVersion flow = createPublishedFlow(
                "preflight-happy-flow",
                modelPreflightFlowYaml("preflight-happy-flow"),
                "ai-blank"
        );

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), "model-b")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.available_models", hasSize(2)))
                .andExpect(jsonPath("$.data.available_models[0].model_id").value("model-a"))
                .andExpect(jsonPath("$.data.available_models[0].name").value("Model A"))
                .andExpect(jsonPath("$.data.available_models[0].description").value("first"))
                .andExpect(jsonPath("$.data.available_models[1].model_id").value("model-b"))
                .andExpect(jsonPath("$.data.selected_model").value("model-b"))
                .andExpect(jsonPath("$.data.defaulted_node_ids", hasSize(1)))
                .andExpect(jsonPath("$.data.defaulted_node_ids[0]").value("ai-blank"))
                .andExpect(jsonPath("$.data.unavailable_model_nodes", hasSize(1)))
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].node_id").value("ai-stale"))
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].configured_model").value("legacy-model"))
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].effective_model").value("model-b"));
    }

    @Test
    void modelPreflightDefaultsSelectionToFirstCatalogModel() throws Exception {
        FlowVersion flow = createPublishedFlow(
                "preflight-default-flow",
                modelPreflightFlowYaml("preflight-default-flow"),
                "ai-blank"
        );

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.selected_model").value("model-a"))
                .andExpect(jsonPath("$.data.defaulted_node_ids[0]").value("ai-blank"))
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].effective_model").value("model-a"));
    }

    @Test
    void modelPreflightReturnsServiceUnavailableWhenCatalogUnavailable() throws Exception {
        catalogPort.stubFailure(RunModelException.catalogUnavailable());
        FlowVersion flow = createPublishedFlow(
                "preflight-unavailable-flow",
                modelPreflightFlowYaml("preflight-unavailable-flow"),
                "ai-blank"
        );

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE"));
    }

    @Test
    void modelPreflightReturnsConflictWhenCapacityLimitReached() throws Exception {
        catalogPort.stubFailure(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                Map.of("max_live_processes", 5, "live_processes", 5, "process_kind", "model_probe")
        ));
        FlowVersion flow = createPublishedFlow(
                "preflight-capacity-flow",
                modelPreflightFlowYaml("preflight-capacity-flow"),
                "ai-blank"
        );

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ACP_PROCESS_LIMIT_REACHED"));
    }

    @Test
    void modelPreflightDeniesProductOwnerFromRunConsole() throws Exception {
        var team = createTeam("po-model-preflight");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject("https://example.com/preflight-po-repo.git", team.getId());
        FlowVersion flow = createPublishedFlow(
                "preflight-po-flow",
                modelPreflightFlowYaml("preflight-po-flow"),
                "ai-blank"
        );

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + productOwnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null, ownProject.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"))
                .andExpect(jsonPath("$.error.message").value("PRODUCT_OWNER cannot launch from run console"));
    }

    @Test
    void modelPreflightRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/runs/model-preflight")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody("any-flow@1.0", null)))
                .andExpect(status().isUnauthorized());
    }

    private String teamUserToken(UUID teamId, TeamRole teamRole) throws Exception {
        String username = "preflight-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        createTeamUser(username, "password123", teamRole, teamId);
        return login(username, "password123");
    }

    private String preflightBody(String flowCanonicalName, String selectedModel) throws Exception {
        return preflightBody(flowCanonicalName, selectedModel, project.getId());
    }

    private String preflightBody(String flowCanonicalName, String selectedModel, UUID projectId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("project_id", projectId);
        payload.put("flow_canonical_name", flowCanonicalName);
        if (selectedModel != null) {
            payload.put("selected_model", selectedModel);
        }
        return objectMapper.writeValueAsString(payload);
    }

    private String modelPreflightFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Model Preflight Flow
                description: Controller test model preflight flow
                status: published
                start_node_id: ai-blank
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-blank
                    title: AI Blank Model
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Implement the requested change.
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: ai-stale

                  - id: ai-stale
                    title: AI Stale Model
                    type: ai
                    routing_type: static
                    model: legacy-model
                    execution_context: []
                    instruction: |
                      Review the implementation.
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    @TestConfiguration
    static class ModelPreflightCatalogConfig {
        @Bean
        @Primary
        ControllableCodingAgentModelCatalogPort controllableCodingAgentModelCatalogPort() {
            return new ControllableCodingAgentModelCatalogPort();
        }
    }

    static class ControllableCodingAgentModelCatalogPort implements CodingAgentModelCatalogPort {
        private final List<AcpModelInfo> models = new ArrayList<>();
        private RuntimeException failure;

        void reset() {
            failure = null;
            models.clear();
            models.add(new AcpModelInfo("model-a", "Model A", "first"));
            models.add(new AcpModelInfo("model-b", "Model B", null));
        }

        void stubFailure(RuntimeException stubbedFailure) {
            failure = stubbedFailure;
        }

        @Override
        public List<AcpModelInfo> loadModels(String codingAgent) {
            if (failure != null) {
                throw failure;
            }
            return List.copyOf(models);
        }
    }
}
