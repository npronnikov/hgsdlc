package ru.hgd.sdlc.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

/**
 * HTTP-граница общего поиска конфигураций запуска: маршрут {@code GET
 * /api/launch-profiles/search} (frontend вызывает именно его), стандартный
 * API-конверт, серверная область доступных проектов и полный контракт
 * конфигурации, пригодный для применения в форму запуска без повторного чтения.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class LaunchProfileSearchIntegrationTest extends RuntimeIntegrationTestBase {

    private static final String PROFILE_NAME = "Ночная сборка";
    private static final String FLOW_ID = "launch-search-flow";
    private static final String FLOW_CANONICAL_NAME = FLOW_ID + "@1.0";

    private Project project;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        configureRuntime(tempDir.resolve("workspace"), null);
        project = createProject(initGitRemoteRepoOnce().toUri().toString());
        createPublishedFlow(FLOW_ID, terminalOnlyFlowYaml(FLOW_ID), "complete");
    }

    @Test
    void savedProfileIsFoundThroughPublicRouteWithEnvelopeAndNullableRepository() throws Exception {
        String token = loginAsTestUser();
        JsonNode saved = saveProfile(token, project.getId(), PROFILE_NAME);

        mockMvc.perform(get("/api/launch-profiles/search")
                        .param("q", "ночн")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(saved.path("id").asText()))
                .andExpect(jsonPath("$.data[0].project_id").value(project.getId().toString()))
                .andExpect(jsonPath("$.data[0].project_name").value(project.getName()))
                .andExpect(jsonPath("$.data[0].name").value(PROFILE_NAME))
                .andExpect(jsonPath("$.data[0].flow_canonical_name").value(FLOW_CANONICAL_NAME))
                .andExpect(jsonPath("$.data[0].publish_mode").value("pr"))
                .andExpect(jsonPath("$.data[0].gate_mode").value("require_all_gates"))
                .andExpect(jsonPath("$.data[0].flow_status").value("ok"))
                .andExpect(jsonPath("$.data[0].repository_alias_status").value("unset"))
                .andExpect(jsonPath("$.data[0].created_by").value("test"))
                .andExpect(jsonPath("$.data[0].resource_version").value(0))
                // конфигурации без артефакт-репозитория легитимно несут null:
                // ключ обязан остаться в ответе, а не уронить сериализацию
                .andExpect(jsonPath("$.data[0]").value(hasKey("flow_repository_alias")))
                .andExpect(jsonPath("$.data[0].flow_repository_alias").value(nullValue()));
    }

    @Test
    void dropdownListsAccessibleProfilesWithoutSearchText() throws Exception {
        String token = loginAsTestUser();
        JsonNode first = saveProfile(token, project.getId(), PROFILE_NAME);
        JsonNode second = saveProfile(token, project.getId(), "Релиз");

        mockMvc.perform(get("/api/launch-profiles")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[*].id", org.hamcrest.Matchers.containsInAnyOrder(
                        first.path("id").asText(), second.path("id").asText())))
                .andExpect(jsonPath("$.data[0].flow_repository_alias").value(nullValue()));
    }

    @Test
    void queryIsTrimmedAndMatchedCaseInsensitively() throws Exception {
        String token = loginAsTestUser();
        saveProfile(token, project.getId(), PROFILE_NAME);

        mockMvc.perform(get("/api/launch-profiles/search")
                        .param("q", "  НОЧНАЯ СБОРКА  ")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value(PROFILE_NAME));
    }

    @Test
    void searchHidesProfilesOfInaccessibleProjects() throws Exception {
        String operatorToken = loginAsTestUser();
        // обе конфигурации сохраняет оператор: проверяется область чтения,
        // а не права на сохранение (у них своя спецификация)
        renameProject(project, "Hidden Project");
        saveProfile(operatorToken, project.getId(), PROFILE_NAME);

        Team team = createTeam("launch-search-" + UUID.randomUUID());
        Project visible = renameProject(
                createProject("https://example.com/launch-search-visible.git", team.getId()),
                "Visible Project");
        JsonNode visibleProfile = saveProfile(operatorToken, visible.getId(), PROFILE_NAME);
        String memberToken = login(createTeamUser(
                "launch-search-" + UUID.randomUUID(), "test", TeamRole.TEAM_MEMBER, team.getId()
        ).getUsername(), "test");

        MvcResult result = mockMvc.perform(get("/api/launch-profiles/search")
                        .param("q", "ночн")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(visibleProfile.path("id").asText()))
                .andExpect(jsonPath("$.data[0].project_id").value(visible.getId().toString()))
                .andExpect(jsonPath("$.data[0].project_name").value("Visible Project"))
                .andReturn();
        // чужой проект не должен просачиваться даже именем
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Hidden Project");

        mockMvc.perform(get("/api/launch-profiles")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(visibleProfile.path("id").asText()));
    }

    @Test
    void searchWithoutMatchesReturnsEmptyData() throws Exception {
        String token = loginAsTestUser();
        saveProfile(token, project.getId(), PROFILE_NAME);

        mockMvc.perform(get("/api/launch-profiles/search")
                        .param("q", "нет-такого-совпадения")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void missingEmptyBlankAndOversizedQueriesReturnEmptyData() throws Exception {
        String token = loginAsTestUser();
        saveProfile(token, project.getId(), PROFILE_NAME);

        for (String query : List.of("", "   ", "x".repeat(101))) {
            mockMvc.perform(get("/api/launch-profiles/search")
                            .param("q", query)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ok"))
                    .andExpect(jsonPath("$.data.length()").value(0));
        }
        mockMvc.perform(get("/api/launch-profiles/search")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void searchRejectsUnauthenticatedRequestWithoutLeakingProfiles() throws Exception {
        saveProfile(loginAsTestUser(), project.getId(), PROFILE_NAME);

        mockMvc.perform(get("/api/launch-profiles/search").param("q", "ночн"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/launch-profiles"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void productOwnerCanLaunchOnlyOpenedProfileWithSavedModes() throws Exception {
        project = createProject(initGitRemoteRepoOnce().toUri().toString());
        String technicalToken = loginAsTestUser();
        JsonNode saved = saveProfile(technicalToken, project.getId(), PROFILE_NAME);
        String ownerUsername = "profile-owner-" + UUID.randomUUID();
        String ownerToken = login(createTeamUser(ownerUsername, "test", TeamRole.PRODUCT_OWNER,
                project.getTeamId()).getUsername(), "test");
        Team foreignTeam = createTeam("profile-foreign-" + UUID.randomUUID());
        String foreignOwnerUsername = "profile-foreign-owner-" + UUID.randomUUID();
        String foreignOwnerToken = login(createTeamUser(foreignOwnerUsername, "test", TeamRole.PRODUCT_OWNER,
                foreignTeam.getId()).getUsername(), "test");

        mockMvc.perform(get("/api/projects/{projectId}/launch-profiles", project.getId())
                        .header("Authorization", "Bearer " + foreignOwnerToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", true,
                                "product_owner_repository_alias", "main",
                                "expected_resource_version", saved.path("resource_version").asLong()))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/projects/{projectId}/launch-profiles", project.getId())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/projects/{projectId}/launch-profiles/{profileId}",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNotFound());

        Map<String, Object> direct = Map.of("flow_canonical_name", FLOW_CANONICAL_NAME,
                "feature_request", "task", "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "direct_push", "gate_mode", "skip_all_gates",
                "repository_aliases", List.of("main"));
        mockMvc.perform(post("/api/projects/{projectId}/runs", project.getId())
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(direct)))
                .andExpect(status().isForbidden());

        String openedBody = mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + technicalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", true,
                                "product_owner_repository_alias", "main",
                                "expected_resource_version", saved.path("resource_version").asLong()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.shared_with_product_owner").value(true))
                .andReturn().getResponse().getContentAsString();
        long openedVersion = objectMapper.readTree(openedBody).path("data").path("resource_version").asLong();

        mockMvc.perform(post("/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "feature_request", "task", "expected_resource_version", saved.path("resource_version").asLong()))))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/projects/{projectId}/launch-profiles", project.getId())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        var worker = fixtureContext.getBean(WorkerRegistrationSession.class);
        var registry = fixtureContext.getBean(WorkerRegistryRepository.class);
        var admission = fixtureContext.getBean(OwnedRunAdmission.class);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var requirements = admission.preflight();
            assertThat(registry.findAssignableWorkers(requirements.profileKey(), requirements.settingsRevision(),
                    requirements.heartbeatTimeout())).containsExactly(worker.identity());
        });
        String runBody = mockMvc.perform(post("/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "feature_request", "task", "expected_resource_version", openedVersion,
                                "flow_canonical_name", "client-supplied-flow",
                                "publish_mode", "direct_push", "gate_mode", "skip_all_gates",
                                "repository_aliases", List.of("client-supplied-repo"),
                                "external_gate_bindings", Map.of("gate", "client-supplied-adapter")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andReturn().getResponse().getContentAsString();
        UUID runId = UUID.fromString(objectMapper.readTree(runBody).path("data").path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        assertThat(run.getPublishMode().apiValue()).isEqualTo("pr");
        assertThat(run.getGateMode().name()).isEqualTo("REQUIRE_ALL_GATES");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED, RunStatus.FAILED,
                RunStatus.PUBLISH_FAILED);

        mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + technicalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", false,
                                "expected_resource_version", openedVersion))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                        project.getId(), saved.path("id").asText())
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "feature_request", "another task", "expected_resource_version", openedVersion))))
                .andExpect(status().isNotFound());
    }

    private JsonNode saveProfile(String token, UUID projectId, String name) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("flow_canonical_name", FLOW_CANONICAL_NAME);
        payload.put("publish_mode", "pr");
        payload.put("gate_mode", "require_all_gates");
        payload.put("external_gate_bindings", Map.of());
        String body = mockMvc.perform(put("/api/projects/" + projectId + "/launch-profiles")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    /** Имена проектов различаемы: проверка области доступа не должна
     *  подтверждаться совпадением фикстурного имени. */
    private Project renameProject(Project target, String name) {
        target.setName(name);
        return projectRepository.save(target);
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Launch profile search flow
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
