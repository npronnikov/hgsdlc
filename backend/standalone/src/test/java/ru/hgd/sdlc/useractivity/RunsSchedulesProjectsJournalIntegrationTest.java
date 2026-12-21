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
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunsSchedulesProjectsJournalIntegrationTest extends RuntimeIntegrationTestBase {

    private static final Duration AWAIT = Duration.ofSeconds(8);
    private static final String FLOW_ID = "journal-runs-flow";

    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private WorkflowRepository workflowRepository;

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
            // на целевую ветку не запускают второй запуск, пока первый активен: закрываем его перед следующим маршрутом
            mockMvc.perform(post("/api/runs/" + runId + "/cancel").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"next route of the check\"}"))
                    .andExpect(status().is2xxSuccessful());
            for (int attempt = 0; attempt < 40 && !terminal(runId); attempt++) {
                Thread.sleep(250);
            }
        }
    }

    private boolean terminal(String runId) throws Exception {
        String status = objectMapper.readTree(mockMvc.perform(get("/api/runs/" + runId)
                        .header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString())
                .path("data").path("status").asText();
        return List.of("completed", "completed_with_issues", "failed", "error", "cancelled").contains(status.toLowerCase(Locale.ROOT));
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

        // создание и обновление профиля — разные действия
        assertThat(await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.create".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())).getEntityTitleSnapshot())
                .isEqualTo("night-build");
        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.update".equals(candidate.getAction())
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

        // выдача доступа — своё действие
        assertThat(await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.product_owner_access.grant".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())).getEntityTitleSnapshot())
                .isEqualTo("shared-profile");
        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.update".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())
                        && details(candidate).has("changes"));
        JsonNode changes = details(event).path("changes");
        assertThat(changes.path("shared_with_product_owner").path("old").asBoolean()).isTrue();
        assertThat(changes.path("shared_with_product_owner").path("new").asBoolean()).isFalse();
        assertThat(changes.path("product_owner_repository_alias").path("old").asText()).isEqualTo("main");
        assertThat(changes.path("product_owner_repository_alias").path("new").isNull()).isTrue();
    }

    @Test
    void launchProfileAndOwnerAccessSavedAgainWithoutChangesAreNotJournaled() throws Exception {
        JsonNode created = saveProfile("night-build", "require_all_gates", null);
        String profileId = created.path("id").asText();
        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.create".equals(candidate.getAction()) && profileId.equals(candidate.getEntityId()));

        // то же состояние профиля: сохранение проходит, событие не пишется
        saveProfile("night-build", "require_all_gates", created.path("resource_version").asLong());

        // доступ product owner: выдача, повтор без изменения и снятие
        String access = "/api/projects/" + project.getId() + "/launch-profiles/" + profileId + "/product-owner-access";
        long granted = setOwnerAccess(access, true, profileVersion());
        setOwnerAccess(access, true, granted);
        setOwnerAccess(access, false, profileVersion());

        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.product_owner_access.revoke".equals(candidate.getAction())
                        && profileId.equals(candidate.getEntityId()));
        Thread.sleep(500);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> profileId.equals(event.getEntityId())).map(UserActivityEventEntity::getAction))
                .containsExactlyInAnyOrder("projects.launch_profiles.create",
                        "projects.launch_profiles.product_owner_access.grant",
                        "projects.launch_profiles.product_owner_access.revoke");
    }

    @Test
    void scheduleRequestAndEnvironmentChangeIsJournaledBySizeAndFact() throws Exception {
        UUID scheduleId = createSchedule();

        // другой текст задачи и новое значение окружения: видны размер и число значений, не содержимое
        Map<String, Object> changed = scheduleBody("Scheduled launch with a longer request", Map.of("REGION", "eu"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(changed)))
                .andExpect(status().isOk());

        UserActivityEventEntity resized = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.update".equals(candidate.getAction()) && scheduleId.toString().equals(candidate.getEntityId()));
        JsonNode changes = details(resized).path("changes");
        assertThat(changes.path("feature_request_chars").path("old").asInt()).isEqualTo("Scheduled launch".length());
        assertThat(changes.path("feature_request_chars").path("new").asInt())
                .isEqualTo("Scheduled launch with a longer request".length());
        assertThat(changes.path("env_number").path("old").asInt()).isZero();
        assertThat(changes.path("env_number").path("new").asInt()).isEqualTo(1);
        assertThat(resized.getDetailsJson()).doesNotContain("Scheduled launch").doesNotContain("eu");
        assertThat(resized.getEntityTitleSnapshot()).isEqualTo(flow.getCanonicalName());

        // тот же размер текста, другое содержание и другое значение окружения: изменение названо фактом
        Map<String, Object> sameSize = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(sameSize)))
                .andExpect(status().isOk());
        await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.update".equals(candidate.getAction()) && details(candidate).has("feature_request_changed"));

        // ничего не изменилось — событие нет
        Map<String, Object> same = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(same)))
                .andExpect(status().isOk());

        // параметра в проекции нет вовсе: изменение всё равно не сходит за «без изменений»
        Map<String, Object> remapped = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        remapped.put("repository_alias_mapping", Map.of("main", flow.getCanonicalName()));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(remapped)))
                .andExpect(status().isOk());

        Thread.sleep(500);
        List<UserActivityEventEntity> updates = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "run_schedules.update".equals(event.getAction())
                        && scheduleId.toString().equals(event.getEntityId())).toList();
        assertThat(updates).hasSize(3);
        UserActivityEventEntity sameSizeEdit = updates.stream()
                .filter(event -> event.getDetailsJson().contains("feature_request_changed")).findFirst().orElseThrow();
        JsonNode facts = details(sameSizeEdit);
        assertThat(facts.path("feature_request_changed").asBoolean()).isTrue();
        assertThat(facts.path("env_changed").asBoolean()).isTrue();
        assertThat(facts.has("changes")).isFalse();
        UserActivityEventEntity mapping = updates.stream()
                .filter(event -> event.getDetailsJson().contains("repository_alias_mapping_changed")).findFirst().orElseThrow();
        assertThat(details(mapping).path("repository_alias_mapping_changed").asBoolean()).isTrue();
        assertThat(mapping.getDetailsJson()).doesNotContain(flow.getCanonicalName());
    }

    @Test
    void projectMcpServerTogglesAreDistinctActionsAndSavingTheSameStateIsNotJournaled() throws Exception {
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = objectMapper.readTree(mockMvc.perform(post("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(mcpServer(name)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String serverId = server.path("id").asText();
        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.mcp_servers.create".equals(candidate.getAction()) && serverId.equals(candidate.getEntityId()));

        // то же состояние: событие нет (сохранение поднимает версию ресурса)
        JsonNode resaved = objectMapper.readTree(mockMvc.perform(put("/api/projects/{projectId}/mcp-servers/{id}",
                        project.getId(), serverId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(withVersion(mcpServer(name),
                        server.path("resource_version").asLong())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        long disabled = mcpEnabled(serverId, false, resaved.path("resource_version").asLong());
        long enabled = mcpEnabled(serverId, true, disabled);
        // включить включённый сервер — запрос без изменения
        mcpEnabled(serverId, true, enabled);

        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.mcp_servers.enable".equals(candidate.getAction()) && serverId.equals(candidate.getEntityId()));
        Thread.sleep(500);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> serverId.equals(event.getEntityId())).map(UserActivityEventEntity::getAction))
                .containsExactlyInAnyOrder("projects.mcp_servers.create", "projects.mcp_servers.disable",
                        "projects.mcp_servers.enable");
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> serverId.equals(event.getEntityId())).map(UserActivityEventEntity::getEntityTitleSnapshot))
                .containsOnly(name);
    }

    @Test
    void projectWebhookTokenRotationIsAFactAndSavingTheSameStateIsNotJournaled() throws Exception {
        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outbound_enabled\":true}"))
                .andExpect(status().isOk());
        String hooks = "/api/projects/" + project.getId() + "/webhooks/outbound";
        String hook = "{\"name\":\"deploy-done\",\"display_name\":\"Deploy done\","
                + "\"url\":\"https://ci.example.com/hook\",\"method\":\"POST\",\"event\":\"RUN_COMPLETED\","
                + "\"header_name\":\"X-Auth\",\"token\":\"first-secret\"}";
        JsonNode created = objectMapper.readTree(mockMvc.perform(post(hooks)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(hook))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String hookId = created.path("id").asText();
        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.create".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));

        // то же состояние с тем же токеном — не изменение
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(hook))
                .andExpect(status().isOk());
        // изменён только токен: виден факт замены, не значение
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(hook.replace("first-secret", "second-secret")))
                .andExpect(status().isOk());

        UserActivityEventEntity rotated = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.update".equals(candidate.getAction()) && details(candidate).has("key_replaced"));
        assertThat(details(rotated).path("key_replaced").asBoolean()).isTrue();
        assertThat(details(rotated).has("changes")).isFalse();
        assertThat(rotated.getDetailsJson()).doesNotContain("first-secret").doesNotContain("second-secret");
        assertThat(rotated.getEntityTitleSnapshot()).isEqualTo("Deploy done");
        Thread.sleep(500);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> hookId.equals(event.getEntityId())).map(UserActivityEventEntity::getAction))
                .containsExactlyInAnyOrder("projects.webhooks.outbound.create", "projects.webhooks.outbound.update");
    }

    @Test
    void tokenInTheHostOfAWebhookAddressIsNotJournaled() throws Exception {
        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outbound_enabled\":true}"))
                .andExpect(status().isOk());
        String hooks = "/api/projects/" + project.getId() + "/webhooks/outbound";
        // у хостинговой системы токен вебхука бывает поддоменом
        String hostToken = "host-canary-" + UUID.randomUUID();
        String rotatedToken = "host-canary-" + UUID.randomUUID();
        JsonNode created = objectMapper.readTree(mockMvc.perform(post(hooks)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(hookBody("https://" + hostToken + ".webhook.example/hook")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String hookId = created.path("id").asText();

        // в журнале — только регистрируемый домен
        UserActivityEventEntity createEvent = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.create".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));
        assertThat(details(createEvent).path("created").path("scheme").asText()).isEqualTo("https");
        assertThat(details(createEvent).path("created").path("host").asText()).isEqualTo("webhook.example");
        assertThat(createEvent.getDetailsJson()).doesNotContain("host-canary-");

        // токен в поддомене заменён, домен тот же: виден факт смены адреса
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookBody("https://" + rotatedToken + ".webhook.example/hook")))
                .andExpect(status().isOk());
        UserActivityEventEntity rotated = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.update".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId())
                        && details(candidate).has("url_changed"));
        assertThat(details(rotated).path("url_changed").asBoolean()).isTrue();
        assertThat(details(rotated).has("changes")).isFalse();
        assertThat(rotated.getDetailsJson()).doesNotContain("host-canary-");
    }

    @Test
    void webhookUrlIsJournaledAsItsDestinationWithoutThePathAndTheQuery() throws Exception {
        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outbound_enabled\":true}"))
                .andExpect(status().isOk());
        String hooks = "/api/projects/" + project.getId() + "/webhooks/outbound";
        // токен — в пути адреса, подпись — в нестандартном параметре запроса
        String pathToken = "path-canary-" + UUID.randomUUID();
        String rotatedToken = "path-canary-" + UUID.randomUUID();
        String querySecret = "signature-canary-" + UUID.randomUUID();
        JsonNode created = objectMapper.readTree(mockMvc.perform(post(hooks)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(hookBody("https://ci.example.com/ok/" + pathToken + "?signature=" + querySecret)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String hookId = created.path("id").asText();

        // создание: схема и домен открыто, путь — длиной, запрос — фактом наличия; поддомен в журнале нет
        UserActivityEventEntity createEvent = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.create".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));
        JsonNode state = details(createEvent).path("created");
        assertThat(state.path("scheme").asText()).isEqualTo("https");
        assertThat(state.path("host").asText()).isEqualTo("example.com");
        assertThat(state.path("path_chars").asInt()).isEqualTo(("/ok/" + pathToken).length());
        assertThat(state.path("has_query").asBoolean()).isTrue();
        assertThat(state.has("url")).isFalse();
        assertThat(createEvent.getDetailsJson()).doesNotContain(pathToken).doesNotContain(querySecret);

        // ротация того, что в пути, при прежних схеме, хосте и размерах: виден факт смены адреса
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookBody("https://ci.example.com/ok/" + rotatedToken + "?signature=" + querySecret)))
                .andExpect(status().isOk());
        UserActivityEventEntity rotated = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.update".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId())
                        && details(candidate).has("url_changed"));
        assertThat(details(rotated).path("url_changed").asBoolean()).isTrue();
        assertThat(details(rotated).has("changes")).isFalse();
        assertThat(rotated.getDetailsJson()).doesNotContain(pathToken).doesNotContain(rotatedToken)
                .doesNotContain(querySecret);

        // смена хоста и исчезновение запроса — было и стало
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookBody("https://hooks.example.org/ok/" + rotatedToken)))
                .andExpect(status().isOk());
        UserActivityEventEntity moved = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.update".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId())
                        && details(candidate).path("changes").has("host"));
        JsonNode changes = details(moved).path("changes");
        assertThat(changes.path("host").path("old").asText()).isEqualTo("example.com");
        assertThat(changes.path("host").path("new").asText()).isEqualTo("example.org");
        assertThat(changes.path("has_query").path("old").asBoolean()).isTrue();
        assertThat(changes.path("has_query").path("new").asBoolean()).isFalse();
        assertThat(details(moved).path("url_changed").asBoolean()).isTrue();
        assertThat(moved.getDetailsJson()).doesNotContain(pathToken).doesNotContain(rotatedToken)
                .doesNotContain(querySecret);
        // сам адрес в продукте не тронут
        JsonNode stored = objectMapper.readTree(mockMvc.perform(get(hooks).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertThat(stored.toString()).contains("https://hooks.example.org/ok/" + rotatedToken);
    }

    @Test
    void catalogueEntryIsJournaledWithItsParametersBeforeAndAfter() throws Exception {
        String admin = loginAsAdmin();
        String flowId = "journal-catalogue-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("flow_id", flowId);
        draft.put("flow_yaml", draftCatalogueYaml(flowId));
        draft.put("resource_version", 0);
        draft.put("coding_agent", "stub");
        draft.put("team_code", "qa");
        draft.put("platform_code", "BACK");
        draft.put("tags", List.of());
        draft.put("flow_kind", "analysis");
        draft.put("risk_level", "low");
        draft.put("scope", "organization");
        draft.put("lifecycle_status", "ACTIVE");

        // новая запись: событие несёт состояние после, без содержимого
        JsonNode saved = objectMapper.readTree(mockMvc.perform(post("/api/flows/" + flowId + "/save")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        UserActivityEventEntity created = await(UserActivityType.USER_MUTATION, candidate ->
                "flows.save".equals(candidate.getAction()) && flowId.equals(candidate.getEntityId()));
        JsonNode after = details(created).path("created");
        assertThat(after.path("name").asText()).isEqualTo("Terminal Flow");
        assertThat(after.path("version").asText()).isEqualTo(saved.path("version").asText());
        assertThat(after.path("status").asText()).isEqualTo("DRAFT");
        assertThat(after.path("risk_level").asText()).isEqualTo("low");
        assertThat(after.path("scope").asText()).isEqualTo("organization");
        assertThat(after.has("content_changed")).isFalse();
        assertThat(details(created).has("changes")).isFalse();
        assertThat(created.getDetailsJson()).doesNotContain("start_node_id");

        // изменены параметры той же записи: было — стало
        draft.put("risk_level", "high");
        draft.put("scope", "team");
        draft.put("resource_version", saved.path("resource_version").asLong());
        mockMvc.perform(post("/api/flows/" + flowId + "/save")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk());
        UserActivityEventEntity changed = await(UserActivityType.USER_MUTATION, candidate ->
                "flows.save".equals(candidate.getAction()) && flowId.equals(candidate.getEntityId())
                        && details(candidate).has("changes"));
        JsonNode changes = details(changed).path("changes");
        assertThat(changes.path("risk_level").path("old").asText()).isEqualTo("low");
        assertThat(changes.path("risk_level").path("new").asText()).isEqualTo("high");
        assertThat(changes.path("scope").path("old").asText()).isEqualTo("organization");
        assertThat(changes.path("scope").path("new").asText()).isEqualTo("team");
        assertThat(changes.has("name")).isFalse();
        assertThat(details(changed).has("created")).isFalse();
        assertThat(changed.getDetailsJson()).doesNotContain("start_node_id");

        // смена жизненного цикла: было — стало
        flow.setLifecycleStatus(FlowLifecycleStatus.ACTIVE);
        workflowRepository.save(flow);
        mockMvc.perform(post("/api/flows/{flowId}/deprecate", flow.getFlowId())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        UserActivityEventEntity deprecated = await(UserActivityType.USER_MUTATION, candidate ->
                "flows.deprecate".equals(candidate.getAction()) && details(candidate).has("changes"));
        JsonNode lifecycle = details(deprecated).path("changes").path("lifecycle_status");
        assertThat(lifecycle.path("old").asText()).isEqualTo("ACTIVE");
        assertThat(lifecycle.path("new").asText()).isEqualTo("DEPRECATED");
        assertThat(deprecated.getDetailsJson()).doesNotContain("start_node_id");
    }

    /** Черновик записи каталога, которую сохраняют через API: содержимое — YAML, которого в журнале быть не должно. */
    private String draftCatalogueYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Journal flow
                status: draft
                start_node_id: complete
                failure_node_id: complete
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

    private String hookBody(String url) throws Exception {
        return objectMapper.writeValueAsString(Map.of("name", "deploy-done", "display_name", "Deploy done",
                "url", url, "method", "POST", "event", "RUN_COMPLETED"));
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
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isEqualTo("Schedule is paused");
        assertThat(event.getProjectId()).isEqualTo(project.getId());
        // отказ записан один раз: его пишет служба запуска, перехватчик не повторяет
        Thread.sleep(500);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(candidate -> "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId()))).hasSize(1);
    }

    /** Ремонт отвечает 200 и при отказе: исход журналу называет статус в теле ответа. */
    @Test
    void catalogueRepairIsJournaledWithTheOutcomeOfItsAnswer() throws Exception {
        MvcResult repaired = mockMvc.perform(put("/api/settings/catalog/repair").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode answer = objectMapper.readTree(repaired.getResponse().getContentAsString()).path("data");

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "settings.catalog.repair.update".equals(candidate.getAction()));
        assertThat(event.getEntityType()).isEqualTo("catalog");
        assertThat(event.getEntityId()).isEqualTo("catalog");
        assertThat(event.getUserId()).isEqualTo("test");
        JsonNode result = details(event);
        assertThat(result.path("repair_status").asText()).isEqualTo(answer.path("status").asText());
        assertThat(result.path("mode").asText()).isEqualTo(answer.path("mode").asText());
        assertThat(result.path("inserted").asInt()).isEqualTo(answer.path("inserted").asInt());
        assertThat(result.path("updated").asInt()).isEqualTo(answer.path("updated").asInt());
        assertThat(result.path("errors_number").asInt()).isEqualTo(answer.path("errors").size());
        boolean failed = "failed".equals(answer.path("status").asText());
        assertThat(event.getResult().name()).isEqualTo(failed ? "FAILURE" : "SUCCESS");
        if (failed) {
            assertThat(event.getErrorCode()).isEqualTo("catalog_repair_failed");
            assertThat(event.getErrorMessage()).isEqualTo(answer.path("message").asText());
        }
        // сами ошибки ремонта — пути и тексты — остаются вне журнала
        assertThat(event.getDetailsJson()).doesNotContain("message");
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

    private long setOwnerAccess(String path, boolean shared, long expectedResourceVersion) throws Exception {
        return objectMapper.readTree(mockMvc.perform(put(path).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", shared, "product_owner_repository_alias", "main",
                                "expected_resource_version", expectedResourceVersion))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("data").path("resource_version").asLong();
    }

    private long profileVersion() throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/projects/{projectId}/launch-profiles", project.getId())
                        .header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data").get(0).path("resource_version").asLong();
    }

    private long mcpEnabled(String serverId, boolean enabled, long expectedResourceVersion) throws Exception {
        return objectMapper.readTree(mockMvc.perform(patch("/api/projects/{projectId}/mcp-servers/{id}/enabled",
                        project.getId(), serverId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "enabled", enabled, "resource_version", expectedResourceVersion))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("data").path("resource_version").asLong();
    }

    private static String mcpServer(String name) {
        return "{\"canonical_name\":\"" + name + "\",\"enabled\":true,"
                + "\"config\":{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}}";
    }

    private static String withVersion(String body, long resourceVersion) {
        return body.replace("\"enabled\":true", "\"enabled\":true,\"resource_version\":" + resourceVersion);
    }

    private Map<String, Object> scheduleBody(String featureRequest, Map<String, String> env) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", project.getId());
        body.put("target_branch", "main");
        body.put("flow_canonical_name", flow.getCanonicalName());
        body.put("feature_request", featureRequest);
        body.put("ai_session_mode", "isolated_attempt_sessions");
        body.put("publish_mode", "local");
        body.put("env", env);
        body.put("cron_expr", "0 */30 * * * *");
        body.put("timezone", "UTC");
        body.put("overlap_strategy", "skip");
        return body;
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
