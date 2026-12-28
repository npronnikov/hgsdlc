package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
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

    /** Создание запуска — самодостаточное событие: что, куда и с какими режимами назвал запрос; текст задачи — не в журнале. */
    @Test
    void runCreatedInsideProjectIsJournaledWithItsIdAndTheFactsOfTheRequest() throws Exception {
        for (String route : List.of("/api/runs", "/api/projects/" + project.getId() + "/runs")) {
            String runId = createRun(route);

            UserActivityEventEntity event = await(UserActivityType.USER_MUTATION,
                    candidate -> runId.equals(candidate.getEntityId()));
            boolean console = route.equals("/api/runs");
            assertThat(event.getAction()).isEqualTo(console ? "runs.create" : "projects.runs");
            assertThat(event.getEntityType()).isEqualTo("run");
            assertThat(event.getUserId()).isEqualTo("test");
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            // объект — созданный запуск; его идентификатор журнал берёт из ответа. Проект события — из пути;
            // у консоли запуска он назван только в теле запроса
            assertThat(event.getEntityId()).isEqualTo(runId);
            // что и с какими режимами запустили — факты самого запроса
            JsonNode details = details(event);
            assertThat(details.path("flow_canonical_name").asText()).isEqualTo(flow.getCanonicalName());
            if (console) {
                assertThat(details.path("project_id").asText()).isEqualTo(project.getId().toString());
            } else {
                assertThat(event.getProjectId()).isEqualTo(project.getId());
            }
            assertThat(details.path("ai_session_mode").asText()).isEqualTo("isolated_attempt_sessions");
            assertThat(details.path("publish_mode").asText()).isEqualTo("local");
            // строку запуска журнал не читает: ни статуса, ни ветки назначения
            assertThat(details.has("status")).isFalse();
            assertThat(details.has("target_branch")).isFalse();
            // текст задачи — содержимое: в событии его нет
            assertThat(stored(event)).doesNotContain("Journal me");
            assertThat(details.has("changes")).isFalse();
            // на целевую ветку не запускают второй запуск, пока первый активен: закрываем его перед следующим маршрутом
            mockMvc.perform(post("/api/runs/" + runId + "/cancel").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"next route of the check\"}"))
                    .andExpect(status().is2xxSuccessful());
            for (int attempt = 0; attempt < 40 && !terminal(runId); attempt++) {
                Thread.sleep(250);
            }
        }
    }

    /**
     * Отмена запуска: комментарий тела — свободный текст, журнал его не читает. Событие называет действие,
     * объект и актёра; контроллер тело не читает.
     */
    @Test
    void runCancellationIsJournaledWithoutTheCommentOfTheRequest() throws Exception {
        String runId = createRun("/api/runs");
        await(UserActivityType.USER_MUTATION, candidate ->
                "runs.create".equals(candidate.getAction()) && runId.equals(candidate.getEntityId()));

        mockMvc.perform(post("/api/runs/" + runId + "/cancel").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"wrong branch\"}"))
                .andExpect(status().is2xxSuccessful());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "runs.cancel".equals(candidate.getAction()) && runId.equals(candidate.getEntityId()));
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getUserId()).isEqualTo("test");
        assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        assertThat(details(event).has("comment")).isFalse();
        assertThat(stored(event)).as("сведения события отмены: без комментария из тела запроса")
                .doesNotContain("wrong branch").doesNotContain("\"comment\"");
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

    /**
     * Подписка на события запуска — опрашиваемое состояние консоли, а не просмотр содержимого: журнал её не
     * пишет. Рядом открыто событие аудита того же запуска — настоящий просмотр; оно записано, значит
     * просмотры включены.
     */
    @Test
    void runEventSubscriptionIsNotAJournaledView() throws Exception {
        enableViews();
        String runId = createRun("/api/runs");
        assertThat(UserActivityRoutes.viewExclusion("/api/events/runs")).isEqualTo(UserActivityRoutes.NOT_VIEW_POLLED);

        mockMvc.perform(get("/api/events/runs").param("runId", runId).param("status", "RUNNING").param("search", "release notes")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().is2xxSuccessful());
        JsonNode audit = objectMapper.readTree(mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertThat(audit.size()).isPositive();
        mockMvc.perform(get("/api/runs/{runId}/audit/{eventId}", runId, audit.get(0).path("event_id").asText())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // подписка ушла в очередь раньше просмотра: строка подписки, будь она, была бы написана уже сейчас
        await(UserActivityType.USER_VIEW, candidate ->
                "runs.audit.get".equals(candidate.getAction()) && runId.equals(candidate.getEntityId()));
        Thread.sleep(500);
        List<UserActivityEventEntity> views = eventsOf(UserActivityType.USER_VIEW);
        assertThat(views).noneMatch(candidate -> "events.runs.get".equals(candidate.getAction()));
        assertThat(views.stream().map(RunsSchedulesProjectsJournalIntegrationTest::stored).toList())
                .noneMatch(text -> text.contains("release notes"));
    }

    /** Что открыли внутри запуска, названо: объект — запуск по идентификатору из пути, вложенный идентификатор — в деталях. */
    @Test
    void auditEventViewNamesTheRunAndTheEventInsideIt() throws Exception {
        enableViews();
        String runId = createRun("/api/runs");
        JsonNode audit = objectMapper.readTree(mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertThat(audit.size()).isPositive();
        String eventId = audit.get(0).path("event_id").asText();

        mockMvc.perform(get("/api/runs/{runId}/audit/{eventId}", runId, eventId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // открытие события — не список событий того же запуска: открыт другой объект, и он назван
        UserActivityEventEntity event = await(UserActivityType.USER_VIEW, candidate ->
                "runs.audit.get".equals(candidate.getAction()) && runId.equals(candidate.getEntityId()));
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(details(event).path("run_id").asText()).isEqualTo(runId);
        assertThat(details(event).path("event_id").asText()).isEqualTo(eventId);
    }

    private void enableViews() throws Exception {
        mockMvc.perform(patch("/api/settings/user-activity/user-view").header("Authorization", "Bearer " + loginAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
    }

    /**
     * Создание и обновление профиля запуска — разные действия: направление называет тело, создание не называет
     * версии, от которой сохраняют. Что именно изменилось, журнал не знает — в строке режимы запроса.
     */
    @Test
    void launchProfileCreateAndUpdateAreDistinctActionsNamedByTheRequestBody() throws Exception {
        JsonNode created = saveProfile("night-build", "require_all_gates", null);
        // первое сохранение новой записи не отличить от создания: версия, от которой сохраняют, ещё нулевая
        JsonNode first = saveProfile("night-build", "require_all_gates", created.path("resource_version").asLong());
        assertThat(first.path("resource_version").asLong()).isPositive();

        saveProfile("night-build", "require_po_gates_only", first.path("resource_version").asLong());

        // сохранение с нулевой версии — тоже создание: обе строки названы созданием
        awaitCount(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.create".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId()), 2);
        List<UserActivityEventEntity> creates = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(candidate -> "projects.launch_profiles.create".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId())).toList();
        assertThat(creates).hasSize(2);
        UserActivityEventEntity create = creates.stream()
                .filter(candidate -> !details(candidate).has("expected_resource_version")).findFirst().orElseThrow();
        assertThat(create.getEntityType()).isEqualTo("launch_profile");
        assertThat(create.getProjectId()).isEqualTo(project.getId());
        assertThat(create.getUserId()).isEqualTo("test");
        assertThat(details(create).has("expected_resource_version")).isFalse();
        assertThat(details(create).path("gate_mode").asText()).isEqualTo("require_all_gates");
        UserActivityEventEntity update = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.update".equals(candidate.getAction())
                        && created.path("id").asText().equals(candidate.getEntityId()));
        assertThat(update.getResult().name()).isEqualTo("SUCCESS");
        // обновление называет версию, от которой сохранили, и режимы запроса; разницы полей нет
        JsonNode updateDetails = details(update);
        assertThat(updateDetails.path("expected_resource_version").asLong(-1L)).isEqualTo(first.path("resource_version").asLong());
        assertThat(updateDetails.path("gate_mode").asText()).isEqualTo("require_po_gates_only");
        assertThat(updateDetails.path("publish_mode").asText()).isEqualTo("local");
        assertThat(updateDetails.path("flow_canonical_name").asText()).isEqualTo(flow.getCanonicalName());
        assertThat(updateDetails.has("changes")).isFalse();
    }

    /** Выдача и снятие доступа product owner — разные действия, направление называет тело запроса. */
    @Test
    void productOwnerAccessGrantAndRevokeAreDistinctActionsNamedByTheRequestBody() throws Exception {
        JsonNode created = saveProfile("shared-profile", "require_all_gates", null);
        String profileId = created.path("id").asText();
        String access = "/api/projects/" + project.getId() + "/launch-profiles/" + profileId + "/product-owner-access";

        long granted = setOwnerAccess(access, true, created.path("resource_version").asLong());
        setOwnerAccess(access, false, granted);

        UserActivityEventEntity grant = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.product_owner_access.grant".equals(candidate.getAction())
                        && profileId.equals(candidate.getEntityId()));
        UserActivityEventEntity revoke = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.product_owner_access.revoke".equals(candidate.getAction())
                        && profileId.equals(candidate.getEntityId()));
        for (UserActivityEventEntity event : List.of(grant, revoke)) {
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            assertThat(event.getEntityType()).isEqualTo("launch_profile");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            assertThat(details(event).has("changes")).isFalse();
        }
    }

    /**
     * Повторные сохранения профиля и доступа — тоже события: направление доступа называет тело, и повторная
     * выдача остаётся выдачей, а не «неизвестным» именем маршрута.
     */
    @Test
    void launchProfileAndOwnerAccessSavedAgainAreJournaledByTheDirectionOfTheBody() throws Exception {
        JsonNode created = saveProfile("night-build", "require_all_gates", null);
        String profileId = created.path("id").asText();
        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.launch_profiles.create".equals(candidate.getAction()) && profileId.equals(candidate.getEntityId()));
        // версия записи становится ненулевой: следующее сохранение — обновление по имени действия
        JsonNode versioned = saveProfile("night-build", "require_all_gates", created.path("resource_version").asLong());

        // то же состояние профиля: сохранение проходит и шагает версию — строка пишется
        saveProfile("night-build", "require_all_gates", versioned.path("resource_version").asLong());

        // доступ product owner: выдача, повтор и снятие
        String access = "/api/projects/" + project.getId() + "/launch-profiles/" + profileId + "/product-owner-access";
        long granted = setOwnerAccess(access, true, profileVersion());
        setOwnerAccess(access, true, granted);
        setOwnerAccess(access, false, profileVersion());

        // создание, сохранение с нулевой версии (тоже создание), обновление, две выдачи и снятие
        awaitCount(UserActivityType.USER_MUTATION, event -> profileId.equals(event.getEntityId()), 6);
        List<UserActivityEventEntity> profileEvents = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> profileId.equals(event.getEntityId())).toList();
        assertThat(profileEvents).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("projects.launch_profiles.create", "projects.launch_profiles.create",
                        "projects.launch_profiles.update", "projects.launch_profiles.product_owner_access.grant",
                        "projects.launch_profiles.product_owner_access.grant", "projects.launch_profiles.product_owner_access.revoke");
        UserActivityEventEntity savedAgain = profileEvents.stream()
                .filter(event -> "projects.launch_profiles.update".equals(event.getAction())).findFirst().orElseThrow();
        JsonNode savedAgainDetails = details(savedAgain);
        // повторное сохранение называет версию, от которой сохранили; разницы полей — даже одной версии — нет
        assertThat(savedAgainDetails.path("expected_resource_version").asLong(-1L)).isEqualTo(versioned.path("resource_version").asLong());
        assertThat(savedAgainDetails.has("changes")).isFalse();
    }

    /**
     * Изменение расписания записывается каждым запросом — с текстом задачи или без изменения: содержимое
     * запроса (текст задачи, значения окружения, маппинг репозиториев) журнал не хранит, хранит его идентификаторы и режимы.
     */
    @Test
    void scheduleUpdatesAreEachJournaledWithoutTheRequestContent() throws Exception {
        UUID scheduleId = createSchedule();
        await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.create".equals(candidate.getAction()) && scheduleId.toString().equals(candidate.getEntityId()));

        Map<String, Object> changed = scheduleBody("Scheduled launch with a longer request", Map.of("REGION", "eu"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(changed)))
                .andExpect(status().isOk());
        Map<String, Object> sameSize = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(sameSize)))
                .andExpect(status().isOk());
        // ничего не изменилось — строка всё равно пишется
        Map<String, Object> same = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(same)))
                .andExpect(status().isOk());
        // параметра, которого прежде не было, тоже хватает для строки
        Map<String, Object> remapped = scheduleBody("Scheduled launch with a longer requesT", Map.of("REGION", "us"));
        remapped.put("repository_alias_mapping", Map.of("main", flow.getCanonicalName()));
        mockMvc.perform(patch("/api/run-schedules/{scheduleId}", scheduleId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(remapped)))
                .andExpect(status().isOk());

        awaitCount(UserActivityType.USER_MUTATION, event -> "run_schedules.update".equals(event.getAction())
                && scheduleId.toString().equals(event.getEntityId()), 4);
        List<UserActivityEventEntity> updates = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "run_schedules.update".equals(event.getAction())
                        && scheduleId.toString().equals(event.getEntityId())).toList();
        assertThat(updates).allSatisfy(event -> {
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            assertThat(event.getEntityType()).isEqualTo("run_schedule");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            JsonNode facts = details(event);
            assertThat(facts.path("flow_canonical_name").asText()).isEqualTo(flow.getCanonicalName());
            assertThat(facts.path("project_id").asText()).isEqualTo(project.getId().toString());
            assertThat(facts.path("ai_session_mode").asText()).isEqualTo("isolated_attempt_sessions");
            assertThat(facts.path("publish_mode").asText()).isEqualTo("local");
            assertThat(facts.has("changes")).isFalse();
            assertThat(stored(event)).doesNotContain("Scheduled launch").doesNotContain("\"eu\"").doesNotContain("\"us\"");
            assertThat(facts.has("env")).isFalse();
            assertThat(facts.has("repository_alias_mapping")).isFalse();
        });
    }

    /**
     * Включение и отключение сервера MCP проекта — разные действия; сохранение того же состояния и включение
     * уже включённого — тоже строки. Команда сервера — не содержимое журнала.
     */
    @Test
    void projectMcpServerTogglesAreDistinctActionsAndEverySaveIsJournaled() throws Exception {
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = objectMapper.readTree(mockMvc.perform(post("/api/projects/{projectId}/mcp-servers", project.getId())
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(mcpServer(name)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String serverId = server.path("id").asText();
        await(UserActivityType.USER_MUTATION, candidate ->
                "projects.mcp_servers.create".equals(candidate.getAction()) && serverId.equals(candidate.getEntityId()));

        // то же состояние: сохранение поднимает версию ресурса — и оставляет строку
        JsonNode resaved = objectMapper.readTree(mockMvc.perform(put("/api/projects/{projectId}/mcp-servers/{id}",
                        project.getId(), serverId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(withVersion(mcpServer(name),
                        server.path("resource_version").asLong())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        long disabled = mcpEnabled(serverId, false, resaved.path("resource_version").asLong());
        long enabled = mcpEnabled(serverId, true, disabled);
        // включить включённый сервер — направление называет тело, строка пишется
        mcpEnabled(serverId, true, enabled);

        awaitCount(UserActivityType.USER_MUTATION, event -> serverId.equals(event.getEntityId()), 5);
        List<UserActivityEventEntity> serverEvents = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> serverId.equals(event.getEntityId())).toList();
        assertThat(serverEvents).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("projects.mcp_servers.create", "projects.mcp_servers.update",
                        "projects.mcp_servers.disable", "projects.mcp_servers.enable", "projects.mcp_servers.enable");
        assertThat(serverEvents).allSatisfy(event -> {
            assertThat(event.getEntityType()).isEqualTo("mcp_server");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            assertThat(stored(event)).doesNotContain("npx").doesNotContain("\"command\"");
        });
    }

    /** Сохранение вебхука с тем же токеном и с заменой токена — обе строки журнала; значение токена — ни в одной. */
    @Test
    void webhookTokenSaveAndRotationAreJournaledWithoutTheToken() throws Exception {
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

        // то же состояние с тем же токеном
        mockMvc.perform(put(hooks + "/" + hookId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(hookWithVersion(hook, 0)))
                .andExpect(status().isOk());
        // изменён только токен
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookWithVersion(hook.replace("first-secret", "second-secret"), 1)))
                .andExpect(status().isOk());

        awaitCount(UserActivityType.USER_MUTATION, event ->
                "projects.webhooks.outbound.update".equals(event.getAction()) && hookId.equals(event.getEntityId()), 2);
        List<UserActivityEventEntity> hookEvents = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> hookId.equals(event.getEntityId())).toList();
        assertThat(hookEvents).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("projects.webhooks.outbound.create", "projects.webhooks.outbound.update",
                        "projects.webhooks.outbound.update");
        assertThat(hookEvents).allSatisfy(event -> {
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            assertThat(event.getEntityType()).isEqualTo("outbound_webhook");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            // факт замены секрета журнал больше не выделяет: замена — рядовая строка сохранения
            assertThat(details(event).has("key_replaced")).isFalse();
            assertThat(stored(event))
                    .doesNotContain("first-secret").doesNotContain("second-secret");
        });
    }

    /** Токен в поддомене адреса вебхука: создание и сохранение записываются, адрес и его части — не в журнале. */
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

        UserActivityEventEntity createEvent = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.create".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));
        // адрес назначения журнал не разбирает: в строке нет ни токена, ни домена
        assertThat(stored(createEvent)).doesNotContain("host-canary-").doesNotContain("webhook.example");

        // токен в поддомене заменён, домен тот же: строка сохранения пишется
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookWithVersion(hookBody("https://" + rotatedToken + ".webhook.example/hook"), 0)))
                .andExpect(status().isOk());
        UserActivityEventEntity saved = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.update".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));
        assertThat(stored(saved)).doesNotContain("host-canary-").doesNotContain("webhook.example");
        assertThat(eventsOf(UserActivityType.USER_MUTATION).toString()).doesNotContain("host-canary-");
    }

    /** Токен в пути адреса вебхука и подпись в параметре запроса: строка есть, тайные части адреса — нет. */
    @Test
    void webhookUrlTokensAreNotJournaled() throws Exception {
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

        UserActivityEventEntity createEvent = await(UserActivityType.USER_MUTATION, candidate ->
                "projects.webhooks.outbound.create".equals(candidate.getAction()) && hookId.equals(candidate.getEntityId()));
        assertThat(stored(createEvent)).doesNotContain(pathToken).doesNotContain(querySecret);

        // ротация того, что в пути
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookWithVersion(hookBody("https://ci.example.com/ok/" + rotatedToken + "?signature=" + querySecret), 0)))
                .andExpect(status().isOk());
        // смена хоста и исчезновение запроса
        mockMvc.perform(put(hooks + "/" + hookId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hookWithVersion(hookBody("https://hooks.example.org/ok/" + rotatedToken), 1)))
                .andExpect(status().isOk());

        awaitCount(UserActivityType.USER_MUTATION, event ->
                "projects.webhooks.outbound.update".equals(event.getAction()) && hookId.equals(event.getEntityId()), 2);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream().filter(event -> hookId.equals(event.getEntityId())).toList())
                .allSatisfy(event -> assertThat(stored(event))
                        .doesNotContain(pathToken).doesNotContain(rotatedToken).doesNotContain(querySecret));
        // сам адрес в продукте не тронут
        JsonNode stored = objectMapper.readTree(mockMvc.perform(get(hooks).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertThat(stored.toString()).contains("https://hooks.example.org/ok/" + rotatedToken);
    }

    /**
     * Сохранение записи каталога и смена её жизненного цикла — каждая строка называет запись; содержимое
     * черновика (YAML) журнал не хранит.
     */
    @Test
    void catalogueEntryIsJournaledWithItsIdAndWithoutItsContent() throws Exception {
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

        JsonNode saved = objectMapper.readTree(mockMvc.perform(post("/api/flows/" + flowId + "/save")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        UserActivityEventEntity created = await(UserActivityType.USER_MUTATION, candidate ->
                "flows.save".equals(candidate.getAction()) && flowId.equals(candidate.getEntityId()));
        assertThat(created.getEntityType()).isEqualTo("flow");

        // изменены параметры той же записи: вторая строка того же действия
        draft.put("risk_level", "high");
        draft.put("scope", "team");
        draft.put("resource_version", saved.path("resource_version").asLong());
        mockMvc.perform(post("/api/flows/" + flowId + "/save")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk());

        // смена жизненного цикла записи каталога: сохранённый черновик каталог ещё не знает, меняют запись теста
        flow.setLifecycleStatus(FlowLifecycleStatus.ACTIVE);
        workflowRepository.save(flow);
        mockMvc.perform(post("/api/flows/{flowId}/deprecate", flow.getFlowId())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        UserActivityEventEntity deprecated = await(UserActivityType.USER_MUTATION, candidate ->
                "flows.deprecate".equals(candidate.getAction()) && flow.getFlowId().equals(candidate.getEntityId()));
        assertThat(deprecated.getEntityId()).isEqualTo(flow.getFlowId());
        assertThat(deprecated.getUserId()).isEqualTo("admin");
        awaitCount(UserActivityType.USER_MUTATION, event -> "flows.save".equals(event.getAction())
                && flowId.equals(event.getEntityId()), 2);
        // YAML черновика и разница параметров — не содержимое журнала
        assertThat(eventsOf(UserActivityType.USER_MUTATION).toString())
                .doesNotContain("start_node_id").doesNotContain("Terminal Flow").doesNotContain("\"changes\"");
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

    /** Версию вебхук не требует и в ответе не называет: тело изменения — то же, что у создания. */
    private String hookWithVersion(String body, long resourceVersion) {
        return body;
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
        assertThat(event.getEntityId()).isEqualTo(scheduleId.toString());
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        assertThat(event.getErrorMessage()).isNull();
        // отказ записан один раз — перехватчик запроса, со своим кодом ответа; служба вторую строку не пишет
        assertThat(event.getStatusCode()).isEqualTo(400);
        Thread.sleep(500);
        assertThat(triggerRows(scheduleId)).hasSize(1);
    }

    /**
     * Ручной запуск, создавший запуск: одна строка запроса с кодом ответа. Служба расписаний журнал не
     * пишет, поэтому идентификатора созданного запуска в строке нет — его знает ответ запроса; проект
     * расписания — тоже: в пути только идентификатор расписания.
     */
    @Test
    void triggerThatCreatedARunIsJournaledOnce() throws Exception {
        UUID scheduleId = createSchedule();
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(
                        post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                                .header("Authorization", "Bearer " + token)
                                .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andReturn();
        String runId = objectMapper.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .path("data").path("last_run_id").asText();
        assertThat(runId).isNotBlank();

        // строку пишет перехватчик — со статусом ответа, сессией и адресом; службу он не дублирует
        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId())
                        && "SUCCESS".equals(candidate.getResult().name()));
        assertThat(event.getEntityType()).isEqualTo("run_schedule");
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getDetailsJson() == null || !details(event).has("run_id"))
                .as("the created run is known to the response, not to the journal row").isTrue();
        // строка одна и называет только расписание: созданный запуск журнал не знает
        Thread.sleep(500);
        assertThat(triggerRows(scheduleId)).hasSize(1);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(candidate -> runId.equals(candidate.getEntityId())))
                .as("manual launch is not journaled as a launch").isEmpty();
    }

    /**
     * Ручной запуск, повторённый с тем же ключом идемпотентности, отвечает сохранённым расписанием:
     * нового запуска нет. Ключ читает сам контроллер, идемпотентный совет запрос не помечает —
     * повтор остаётся в журнале второй строкой.
     */
    @Test
    void triggerRepeatedWithTheSameKeyIsJournaledTwice() throws Exception {
        UUID scheduleId = createSchedule();
        String key = UUID.randomUUID().toString();
        org.springframework.test.web.servlet.MvcResult first = mockMvc.perform(
                        post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                                .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();
        String runId = objectMapper.readTree(first.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .path("data").path("last_run_id").asText();
        assertThat(runId).isNotBlank();

        // клиент повторил запрос: ответ сохранённый — тот же запуск, второго нет
        org.springframework.test.web.servlet.MvcResult replayed = mockMvc.perform(
                        post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                                .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(replayed.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .path("data").path("last_run_id").asText()).isEqualTo(runId);

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.trigger".equals(candidate.getAction()) && scheduleId.toString().equals(candidate.getEntityId()));
        assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        Thread.sleep(500);
        assertThat(triggerRows(scheduleId)).hasSize(2);
    }

    /** Тот же ключ у другого расписания — другая команда: шлюз выполняет её, и журнал пишет её отдельной строкой. */
    @Test
    void triggerKeyReusedForAnotherScheduleIsAnotherCommandAndIsJournaled() throws Exception {
        UUID first = createSchedule();
        UUID second = createSchedule();
        String key = UUID.randomUUID().toString();
        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", first)
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk());

        // запуску второго расписания может мешать активный запуск первого: тогда ответ «без эффекта» — тоже строка
        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", second)
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk());

        await(UserActivityType.USER_MUTATION, candidate -> "run_schedules.trigger".equals(candidate.getAction())
                && second.toString().equals(candidate.getEntityId()));
        Thread.sleep(500);
        assertThat(triggerRows(first)).hasSize(1);
        assertThat(triggerRows(second)).as("the same key names another command for another schedule").hasSize(1);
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
            assertThat(event.getErrorMessage()).isNull();
        }
        // сами ошибки ремонта — пути и тексты — остаются вне журнала
        assertThat(stored(event)).doesNotContain("message");
    }

    /**
     * Ручной запуск расписания архивного проекта отвечает успехом, не создав запуска: строка одна —
     * запроса, с кодом ответа; журнал узнаёт только ответ, пометки от службы не получает.
     */
    @Test
    void triggerThatCreatedNoRunIsJournaledByItsResponse() throws Exception {
        UUID scheduleId = createSchedule();
        jdbcTemplate.update("UPDATE projects SET status = 'ARCHIVED' WHERE id = ?", project.getId());

        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.last_run_id").isEmpty());

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION, candidate ->
                "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId()));
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getUserId()).isEqualTo("test");
        Thread.sleep(500);
        assertThat(triggerRows(scheduleId)).hasSize(1);
    }

    private List<UserActivityEventEntity> triggerRows(UUID scheduleId) {
        return eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(candidate -> "run_schedules.trigger".equals(candidate.getAction())
                        && scheduleId.toString().equals(candidate.getEntityId())).toList();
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
        assertThat(event.getEntityType()).isEqualTo("run_schedule");
        assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        // удалённая запись и её расписание журнал не снимает
        assertThat(details(event).has("deleted")).isFalse();
        assertThat(details(event).has("before")).isFalse();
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

    /** Всё, что строка журнала хранит текстом: сведения, сообщение, заголовок объекта. */
    private static String stored(UserActivityEventEntity event) {
        return event.getDetailsJson() + " " + event.getErrorMessage() + " " + event.getEntityTitleSnapshot();
    }

    /** Ждёт, пока строк, удовлетворяющих признаку, станет не меньше нужного числа. */
    private void awaitCount(UserActivityType type, Predicate<UserActivityEventEntity> criteria, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + AWAIT.toNanos();
        List<UserActivityEventEntity> matching = List.of();
        while (System.nanoTime() < deadline) {
            matching = eventsOf(type).stream().filter(criteria).toList();
            if (matching.size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("fewer than " + expected + " matching " + type + " events within " + AWAIT
                + "; found " + matching.stream().map(event -> event.getAction() + "/" + event.getEntityId()).toList());
    }

    private JsonNode details(UserActivityEventEntity event) {
        try {
            return event.getDetailsJson() == null ? objectMapper.readTree("{}") : objectMapper.readTree(event.getDetailsJson());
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
