package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogClient;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.RunModelCatalogConfirmation;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false", "catalog.seed.repo-url="})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class RunModelPreflightControllerTest extends RuntimeIntegrationTestBase {
    private static final Duration HEARTBEAT_TIMEOUT = Duration.ofMinutes(2);

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired
    private WorkerModelCatalogStore catalog;
    @Autowired
    private WorkerRegistryRepository registry;
    @Autowired
    private RuntimeModelSelection modelSelection;
    @MockBean
    private WorkerModelCatalogClient refresh;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM agent_model_catalog");
        jdbcTemplate.update("DELETE FROM run_workers");
        var remoteRepo = initGitRemoteRepoOnce();
        configureRuntime(tempDir.resolve("workspace"), remoteRepo.toUri().toString());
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
        var snapshot = publishCatalog();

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
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].effective_model").value("model-b"))
                .andExpect(jsonPath("$.data.catalog.schema_version").value(RunModelCatalogConfirmation.SCHEMA_VERSION))
                .andExpect(jsonPath("$.data.catalog.profile_key").value(snapshot.profileKey()))
                .andExpect(jsonPath("$.data.catalog.execution_profile_key").value(snapshot.executionProfileKey()))
                .andExpect(jsonPath("$.data.catalog.profile_revision").value(snapshot.profileRevision()))
                .andExpect(jsonPath("$.data.catalog.catalog_revision").value(snapshot.catalogRevision()));
        verifyNoInteractions(refresh);
    }

    @Test
    void modelPreflightDefaultsSelectionToFirstCatalogModel() throws Exception {
        FlowVersion flow = createPublishedFlow(
                "preflight-default-flow",
                modelPreflightFlowYaml("preflight-default-flow"),
                "ai-blank"
        );
        var snapshot = publishCatalog();

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.selected_model").value("model-a"))
                .andExpect(jsonPath("$.data.defaulted_node_ids[0]").value("ai-blank"))
                .andExpect(jsonPath("$.data.unavailable_model_nodes[0].effective_model").value("model-a"))
                .andExpect(jsonPath("$.data.catalog.catalog_revision").value(snapshot.catalogRevision()));
        verifyNoInteractions(refresh);
    }

    @Test
    void modelPreflightReturnsServiceUnavailableWhenCatalogUnavailable() throws Exception {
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
        var selection = modelSelection.current();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM agent_model_catalog
                WHERE profile_key=? AND refresh_json IS NOT NULL AND snapshot_json IS NULL
                """, Long.class, selection.catalogKey())).isEqualTo(1);
        var checkId = catalog.readOrRequest(selection).checkId().orElseThrow();
        assertThat(catalog.checkStatus(selection, checkId, HEARTBEAT_TIMEOUT).state()).isEqualTo(CheckState.WAITING_FOR_WORKER);
        assertThat(catalog.read(selection)).isEmpty();
        verifyNoInteractions(refresh);
    }

    @Test
    void modelPreflightReturnsServiceUnavailableWhenDiscoveryIsBusyAndSnapshotExpired() throws Exception {
        FlowVersion flow = createPublishedFlow(
                "preflight-capacity-flow",
                modelPreflightFlowYaml("preflight-capacity-flow"),
                "ai-blank"
        );
        var selection = modelSelection.current();
        var worker = registerReadyWorker(selection);
        var snapshot = publishCatalog(selection, worker);
        var stored = (ObjectNode) objectMapper.readTree(jdbcTemplate.queryForObject(
                "SELECT snapshot_json FROM agent_model_catalog WHERE profile_key=?", String.class, snapshot.profileKey()));
        stored.put("valid_until", "2000-01-01T00:00:00Z");
        String expired = objectMapper.writeValueAsString(stored);
        jdbcTemplate.update("UPDATE agent_model_catalog SET snapshot_json=? WHERE profile_key=?", expired, snapshot.profileKey());
        when(refresh.refresh(eq(selection), any(UUID.class))).thenAnswer(request -> {
            var claim = catalog.claim(selection, worker, HEARTBEAT_TIMEOUT, request.getArgument(1, UUID.class)).orElseThrow();
            assertThat(catalog.finish(claim, Outcome.BUSY, List.of(), HEARTBEAT_TIMEOUT)).isTrue();
            return false;
        });

        mockMvc.perform(post("/api/runs/model-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody(flow.getCanonicalName(), null)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE"));

        var checkId = catalog.readOrRequest(selection).checkId().orElseThrow();
        verify(refresh).refresh(selection, checkId);
        assertThat(catalog.checkStatus(selection, checkId, HEARTBEAT_TIMEOUT).state()).isEqualTo(CheckState.QUEUED);
        assertThat(catalog.read(selection)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT snapshot_json FROM agent_model_catalog WHERE profile_key=?",
                String.class, snapshot.profileKey())).isEqualTo(expired);
        assertThat(jdbcTemplate.queryForObject("SELECT catalog_revision FROM agent_model_catalog WHERE profile_key=?",
                Long.class, snapshot.profileKey())).isEqualTo(snapshot.catalogRevision());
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
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Long.class)).isZero();
        verifyNoInteractions(refresh);
    }

    @Test
    void modelPreflightRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/runs/model-preflight")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preflightBody("any-flow@1.0", null)))
                .andExpect(status().isUnauthorized());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Long.class)).isZero();
        verifyNoInteractions(refresh);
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

    private CatalogModels publishCatalog() {
        var selection = modelSelection.current();
        return publishCatalog(selection, registerReadyWorker(selection));
    }

    private Identity registerReadyWorker(Selection selection) {
        var worker = new Identity("preflight-fixture-" + UUID.randomUUID(), UUID.randomUUID());
        assertThat(registry.insertStarting(new Registration(worker, URI.create("http://127.0.0.1:1"),
                tempDir.toString(), selection.executionProfileKey(), 3))).isTrue();
        assertThat(registry.recordSettingsApplied(worker, selection.settingsRevision(), 3)).isTrue();
        assertThat(registry.markReady(worker, selection.settingsRevision())).isTrue();
        return worker;
    }

    private CatalogModels publishCatalog(Selection selection, Identity worker) {
        var checkId = catalog.readOrRequest(selection).checkId().orElseThrow();
        var claim = catalog.claim(selection, worker, HEARTBEAT_TIMEOUT, checkId).orElseThrow();
        assertThat(catalog.finish(claim, Outcome.PUBLISH, List.of(new AcpModelInfo("model-a", "Model A", "first"),
                new AcpModelInfo("model-b", "Model B", null)), HEARTBEAT_TIMEOUT)).isTrue();
        return catalog.read(selection).orElseThrow();
    }
}
