package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Контракт записей, которые собирает HTTP-слой, на настоящем конвейере запроса: отказ в доступе,
 * каждое успешное изменение (в том числе сохранившее те же значения), замена секрета, объект просмотра
 * и настройки, чтение журнала.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
// сценарий первой установки настроек ждёт пустых кэшей приложения: свежий контекст со своей базой,
// иначе в общем контексте отвечают значения, сохранённые соседями
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalCaptureContractIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String OPERATOR_OR_TEAM_MEMBER =
            "ADMIN, FLOW_CONFIGURATOR, TEAM_MEMBER, DEV, QA, SA";
    private static final String ANY_ROLE_BUT_AUDITOR =
            "ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, DEV, QA, SA, TEAM_MEMBER";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private ProjectRepository projectRepository;
    @Autowired
    private TeamRepository teamRepository;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void denialsCarryAStableCodeTheDeniedObjectAndTheRequiredRole() throws Exception {
        String admin = adminToken();
        String devToken = login(newUser(admin, null, "DEV"), PASSWORD);
        String productOwnerToken = login(newUser(admin, null, "PRODUCT_OWNER"), PASSWORD);
        String auditorName = newUser(admin, "AUDITOR", null);
        String auditorToken = login(auditorName, PASSWORD);
        Project own = project(DEFAULT_TEAM_ID);
        Project foreign = project(UUID.randomUUID().toString());

        MvcResult notFound = mockMvc.perform(get("/api/projects/" + foreign.getId())
                        .header("Authorization", "Bearer " + devToken))
                .andExpect(status().isNotFound()).andReturn();
        // ответ клиенту не меняется: объект «не найден», его существование не раскрывается
        assertThat(notFound.getResponse().getContentAsString())
                .contains("\"code\":\"not_found\"").contains("Project not found: " + foreign.getId());
        mockMvc.perform(json(post("/api/projects/" + own.getId() + "/webhooks/outbound"), productOwnerToken)
                        .content("{\"name\":\"hook\",\"url\":\"https://ci.example.com/hook\",\"method\":\"POST\","
                                + "\"event\":\"RUN_COMPLETED\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(post("/api/projects"), devToken)
                        .content("{\"name\":\"Foreign\",\"team_id\":\"" + foreign.getTeamId() + "\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + devToken))
                .andExpect(status().isForbidden());
        MvcResult auditorDenied = mockMvc.perform(get("/api/projects").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isForbidden()).andReturn();
        mockMvc.perform(json(post("/api/external/v1/runs/launch"), devToken).content("{}"))
                .andExpect(status().isForbidden());

        awaitCount(UserActivityType.ACCESS_DENIED, 6);
        List<UserActivityEventEntity> denials = events(UserActivityType.ACCESS_DENIED);
        assertThat(denials).allSatisfy(event -> assertThat(event.getResult().name()).isEqualTo("DENIED"));

        UserActivityEventEntity foreignObject = byAction(denials, "projects.get");
        assertThat(foreignObject.getErrorCode()).isEqualTo("access_denied_foreign_object");
        assertThat(foreignObject.getErrorMessage()).isNull();
        // текст отказа журнал не хранит: отказ назван только стабильным кодом
        assertThat(details(foreignObject).has("reason")).isFalse();
        // проверки на уровне объекта роль не называют — ключ всё равно пишет это прямо
        assertThat(details(foreignObject).path("required_role").asText()).isEqualTo("n/a (object-level access)");
        // отказ по пути проекта называет проект
        assertThat(foreignObject.getEntityType()).isEqualTo("project");
        assertThat(foreignObject.getEntityId()).isEqualTo(foreign.getId().toString());
        // название объекта журнал не читает: отказ называет его идентификатором из пути
        assertThat(foreignObject.getEntityTitleSnapshot()).isNull();
        assertThat(foreignObject.getProjectId()).isEqualTo(foreign.getId());
        assertThat(foreignObject.getStatusCode()).isEqualTo(404);

        UserActivityEventEntity ownerRestriction = byAction(denials, "projects.webhooks.outbound.create");
        assertThat(ownerRestriction.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(ownerRestriction).path("required_role").asText()).isEqualTo(OPERATOR_OR_TEAM_MEMBER);
        // создание вложенного ресурса без своего идентификатора — отказ в проекте
        assertThat(ownerRestriction.getEntityType()).isEqualTo("project");
        assertThat(ownerRestriction.getEntityId()).isEqualTo(own.getId().toString());

        assertThat(byAction(denials, "projects.create").getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(byAction(denials, "projects.create")).path("required_role").asText())
                .isEqualTo("ADMIN, FLOW_CONFIGURATOR");

        assertThat(byAction(denials, "user_activity.get").getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(byAction(denials, "user_activity.get")).path("required_role").asText())
                .isEqualTo("ADMIN, AUDITOR");

        UserActivityEventEntity auditor = byAction(denials, "http.get");
        // проверка назвала недостающую роль, не бросая исключения: код — тот же, что у отказа из службы
        assertThat(auditor.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(auditor).path("required_role").asText()).isEqualTo(ANY_ROLE_BUT_AUDITOR);
        assertThat(auditor.getUserId()).isEqualTo(auditorName);
        // отказ до обработчика тоже возвращает идентификатор, под которым он записан
        assertThat(auditorDenied.getResponse().getHeader("X-Request-Id")).isEqualTo(auditor.getRequestId());

        UserActivityEventEntity urlRule = byAction(denials, "http.post");
        assertThat(urlRule.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(urlRule.getErrorMessage()).isNull();
        assertThat(details(urlRule).path("required_role").asText()).isEqualTo("API_KEY");
    }

    /**
     * Каждый успешный запрос изменения оставляет строку — и тот, что сохранил те же значения: журнал не
     * сравнивает состояние до и после. Неудачный запрос записывается неудачей с кодом ответа.
     */
    @Test
    void everySuccessfulChangeRequestIsJournaledEvenWhenItSavedTheSameValues() throws Exception {
        String admin = adminToken();

        // проект: то же описание — дважды; устаревшая версия — неудачное изменение
        String projectId = project(DEFAULT_TEAM_ID).getId().toString();
        mockMvc.perform(json(patch("/api/projects/" + projectId), admin)
                        .content("{\"description\":\"Same description\",\"resource_version\":0}"))
                .andExpect(status().isOk());
        mockMvc.perform(json(patch("/api/projects/" + projectId), admin)
                        .content(objectMapper.writeValueAsString(Map.of("description", "Same description",
                                "resource_version", resourceVersion("/api/projects/" + projectId, admin)))))
                .andExpect(status().isOk());
        mockMvc.perform(json(patch("/api/projects/" + projectId), admin)
                        .content("{\"description\":\"Same description\",\"resource_version\":100500}"))
                .andExpect(status().isConflict());

        // команда: создание и сохранение того же имени
        String teamName = "Contract team " + UUID.randomUUID().toString().substring(0, 8);
        JsonNode team = data(mockMvc.perform(json(post("/api/admin/teams"), admin)
                        .content("{\"name\":\"" + teamName + "\"}"))
                .andExpect(status().isCreated()).andReturn());
        UserActivityEventEntity teamCreated = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "admin.teams.create".equals(event.getAction()));
        assertThat(teamCreated.getEntityType()).isEqualTo("team");
        assertThat(teamCreated.getEntityId()).isEqualTo(team.path("id").asText());
        mockMvc.perform(json(patch("/api/admin/teams/" + team.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(Map.of("name", teamName,
                                "resource_version", team.path("resource_version").asLong()))))
                .andExpect(status().isOk());

        // провайдер хранилища исходников без нового ключа: те же значения
        JsonNode provider = createScmProvider(admin);
        String providerBody = objectMapper.writeValueAsString(scmProvider(provider.path("name").asText(), "git-bot"));
        mockMvc.perform(json(patch("/api/settings/scm-providers/" + provider.path("id").asText()), admin)
                        .content(providerBody))
                .andExpect(status().isOk());

        // сервер MCP из общих настроек: то же состояние; включение и отключение — разные действия
        String serverName = "contract-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), admin)
                        .content(objectMapper.writeValueAsString(mcpServer(serverName, Map.of("kind", "PLAIN", "value", "eu")))))
                .andExpect(status().isCreated()).andReturn());
        // сохранение без изменения поднимает версию ресурса — строка всё равно пишется
        JsonNode resaved = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + server.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(mcpServerUpdated(serverName,
                                Map.of("kind", "PLAIN", "value", "eu"), server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());

        String serverId = server.path("id").asText();
        long disabledVersion = setMcpEnabled(admin, serverId, false, resaved.path("resource_version").asLong());
        long enabledVersion = setMcpEnabled(admin, serverId, true, disabledVersion);
        // включить уже включённый сервер — направление называет тело, строка пишется
        setMcpEnabled(admin, serverId, true, enabledVersion);

        // раздел настроек: то же значение расписания очистки — ещё одна строка
        String cron = otherCleanupCron(admin);
        mockMvc.perform(json(put("/api/settings/runtime"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", cron))))
                .andExpect(status().isOk());
        mockMvc.perform(json(put("/api/settings/runtime"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", cron))))
                .andExpect(status().isOk());

        settled();
        List<UserActivityEventEntity> projectUpdates = actionsOf(UserActivityType.USER_MUTATION, "projects.update", projectId);
        assertThat(projectUpdates).extracting(UserActivityEventEntity::getResult).containsExactlyInAnyOrder(
                ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS,
                ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS,
                ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE);
        // отказ по устаревшей версии — с кодом ответа, оба успешных сохранения — без ошибки
        assertThat(projectUpdates).filteredOn(event -> event.getResult() == ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE)
                .singleElement().satisfies(event -> assertThat(event.getStatusCode()).isEqualTo(409));
        assertThat(projectUpdates).filteredOn(event -> event.getResult() == ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS)
                .allSatisfy(event -> assertThat(event.getErrorCode()).isNull());
        assertThat(actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, "admin.teams.", team.path("id").asText())).extracting(UserActivityEventEntity::getAction)
                .containsExactly("admin.teams.update", "admin.teams.create");
        assertThat(actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.scm_providers.", provider.path("id").asText())).extracting(UserActivityEventEntity::getAction)
                .containsExactly("settings.scm_providers.update", "settings.scm_providers.create");
        assertThat(actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.mcp_servers.", serverId)).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("settings.mcp_servers.create", "settings.mcp_servers.update",
                        "settings.mcp_servers.disable", "settings.mcp_servers.enable", "settings.mcp_servers.enable");
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> "settings.runtime.update".equals(event.getAction())).count()).isEqualTo(2);
    }

    @Test
    void secretRotationIsJournaledAsAnEventAndNeverAsAValue() throws Exception {
        String admin = adminToken();
        JsonNode provider = createScmProvider(admin);
        String rotated = "rotated-" + UUID.randomUUID();

        // изменён только ключ доступа: строка изменения есть, факта замены и значения в ней нет
        Map<String, Object> rotationRequest = scmProvider(provider.path("name").asText(), "git-bot");
        rotationRequest.put("api_token", rotated);
        mockMvc.perform(json(patch("/api/settings/scm-providers/" + provider.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(rotationRequest)))
                .andExpect(status().isOk());

        UserActivityEventEntity rotation = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.scm_providers.update".equals(event.getAction())
                        && provider.path("id").asText().equals(event.getEntityId()));
        assertThat(rotation.getEntityType()).isEqualTo("scm_provider");
        assertThat(rotation.getEntityId()).isEqualTo(provider.path("id").asText());
        assertThat(details(rotation).has("key_replaced")).isFalse();
        assertThat(details(rotation).has("changes")).isFalse();
        // событие без сведений и без текста ошибки: ни факта замены, ни значения
        assertThat(rotation.getDetailsJson()).isNull();
        assertThat(rotation.getErrorMessage()).isNull();

        // сервер MCP: то же содержимое и то же секретное значение, затем другое — оба сохранения оставляют строку
        String serverName = "secret-" + UUID.randomUUID().toString().substring(0, 8);
        String first = "tok_live_" + UUID.randomUUID();
        String second = "tok_live_" + UUID.randomUUID();
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), admin)
                        .content(objectMapper.writeValueAsString(mcpServer(serverName, Map.of("kind", "SECRET", "value", first)))))
                .andExpect(status().isCreated()).andReturn());
        String serverId = server.path("id").asText();
        JsonNode resavedView = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + serverId), admin)
                        .content(objectMapper.writeValueAsString(mcpServerUpdated(serverName,
                                Map.of("kind", "SECRET", "value", first), server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());
        mockMvc.perform(json(put("/api/settings/mcp-servers/" + serverId), admin)
                        .content(objectMapper.writeValueAsString(mcpServerUpdated(serverName,
                                Map.of("kind", "SECRET", "value", second), resavedView.path("resource_version").asLong()))))
                .andExpect(status().isOk());

        settled();
        List<UserActivityEventEntity> serverEvents = actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED,
                "settings.mcp_servers.", serverId);
        assertThat(serverEvents).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("settings.mcp_servers.create", "settings.mcp_servers.update",
                        "settings.mcp_servers.update");
        assertThat(serverEvents.toString()).doesNotContain("tok_live_").doesNotContain("secret_id");
    }

    @Test
    void apiKeyProjectListsAreJournaledWithTheRequestedIdsAndEachRevokeIsItsOwnEvent() throws Exception {
        String admin = adminToken();
        String first = project(DEFAULT_TEAM_ID).getId().toString();
        String second = project(DEFAULT_TEAM_ID).getId().toString();
        JsonNode key = data(mockMvc.perform(json(post("/api/settings/api-keys"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("name", "contract-" + UUID.randomUUID().toString().substring(0, 6),
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(first)))))
                .andExpect(status().isCreated()).andReturn()).path("key");
        String keyId = key.path("id").asText();
        await(UserActivityType.ADMIN_SETTINGS_CHANGED, event -> "settings.api_keys.create".equals(event.getAction()));

        String projects = "/api/settings/api-keys/" + keyId + "/projects";
        // список из тела запроса — факт события: тот же список, другой, и снова тот же
        for (String projectId : List.of(first, second, second)) {
            mockMvc.perform(json(put(projects), admin)
                            .content(objectMapper.writeValueAsString(Map.of("allowed_project_ids", List.of(projectId)))))
                    .andExpect(status().isOk());
            UserActivityEventEntity saved = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                    event -> "settings.api_keys.projects".equals(event.getAction())
                            && keyId.equals(event.getEntityId()) && details(event).has("allowed_project_ids")
                            && projectId.equals(details(event).path("allowed_project_ids").get(0).asText()));
            assertThat(saved.getResult().name()).isEqualTo("SUCCESS");
        }

        String revoke = "/api/settings/api-keys/" + keyId + "/revoke";
        mockMvc.perform(post(revoke).header("Authorization", "Bearer " + admin)).andExpect(status().isOk());
        // повтор отзыва отвечает успехом — и тоже остаётся строкой
        mockMvc.perform(post(revoke).header("Authorization", "Bearer " + admin)).andExpect(status().isOk());

        settled();
        assertThat(actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.api_keys.projects", keyId)).hasSize(3);
        assertThat(actionsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.api_keys.revoke", keyId)).hasSize(2);
    }

    @Test
    void settingsChangeNamesItsSectionAsItsObject() throws Exception {
        String admin = adminToken();

        mockMvc.perform(json(put("/api/settings/runtime"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", otherCleanupCron(admin)))))
                .andExpect(status().isOk());

        UserActivityEventEntity settings = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.runtime.update".equals(event.getAction()));
        assertThat(settings.getEntityType()).isEqualTo("system_settings");
        assertThat(settings.getEntityId()).isEqualTo("runtime");
        // значение настройки — не факт события: журнал знает объект и исход, разницы полей нет
        assertThat(details(settings).has("changes")).isFalse();
        assertThat(String.valueOf(settings.getDetailsJson())).doesNotContain("workspace_cleanup_cron");
    }

    /**
     * Сохранение правил проекта записывается каждым запросом, каким бы ни был текст: его размер и содержание
     * журнал не снимает.
     */
    @Test
    void savingProjectRulesIsAlwaysJournaledWithoutTheText() throws Exception {
        String admin = adminToken();
        Project project = project(DEFAULT_TEAM_ID);
        String rules = "/api/projects/" + project.getId() + "/rules";

        mockMvc.perform(json(patch(rules), admin)
                        .content("{\"rules_bootstrap_markdown\":\"Use trunk-based flow\",\"resource_version\":0}"))
                .andExpect(status().isOk());
        UserActivityEventEntity set = await(UserActivityType.USER_MUTATION,
                event -> "projects.rules".equals(event.getAction()) && project.getId().toString().equals(event.getEntityId()));

        // текст той же длины, затем тот же текст
        for (String text : List.of("Use trunk-based Flow", "Use trunk-based Flow")) {
            mockMvc.perform(json(patch(rules), admin).content(objectMapper.writeValueAsString(Map.of(
                    "rules_bootstrap_markdown", text,
                    "resource_version", resourceVersion("/api/projects/" + project.getId(), admin)))))
                    .andExpect(status().isOk());
        }

        settled();
        List<UserActivityEventEntity> saves = actionsOf(UserActivityType.USER_MUTATION, "projects.rules",
                project.getId().toString());
        assertThat(saves).hasSize(3).extracting(UserActivityEventEntity::getId).contains(set.getId());
        assertThat(saves).allSatisfy(event -> {
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            assertThat(details(event).has("changes")).isFalse();
            assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("trunk-based");
        });
    }

    // списки и разделы администрирования — не просмотр: строк они не оставляют; карточка объекта записывается
    @Test
    void listsAndAdminSectionsLeaveNoViewWhileTheObjectViewNamesTheObject() throws Exception {
        String admin = adminToken();
        enableViews(admin);
        awaitCount(UserActivityType.ADMIN_AUDIT_TOGGLED, 1);
        Project project = project(DEFAULT_TEAM_ID);
        String viewerName = newUser(admin, null, "DEV");
        String viewer = login(viewerName, PASSWORD);

        mockMvc.perform(get("/api/flows").header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());
        mockMvc.perform(get("/api/settings/mcp-servers").header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());
        mockMvc.perform(get("/api/projects/" + project.getId() + "/mcp-servers").header("Authorization", "Bearer " + viewer))
                .andExpect(status().isOk());
        // карточка прочитана последней: её строка записывается после всего прочитанного раньше — по ней видно, что списки не записались
        mockMvc.perform(get("/api/projects/" + project.getId()).header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());

        awaitCount(UserActivityType.USER_VIEW, 1);
        List<UserActivityEventEntity> views = events(UserActivityType.USER_VIEW);
        assertThat(views).hasSize(1);
        // просмотр одной записи называет её идентификатором; название записи — не содержимое события просмотра
        UserActivityEventEntity projectView = byAction(views, "projects.get");
        assertThat(projectView.getUserId()).isEqualTo(viewerName);
        assertThat(projectView.getEntityType()).isEqualTo("project");
        assertThat(projectView.getEntityId()).isEqualTo(project.getId().toString());
        assertThat(projectView.getEntityTitleSnapshot()).isNull();
        assertThat(details(projectView).path("view_kind").asText()).isEqualTo("resource");
        assertThat(projectView.getDetailsJson()).doesNotContain(project.getName());
    }

    @Test
    void journalReadsAndExportNameTheJournalCarryTheSchemaVersionAndReturnTheRequestId() throws Exception {
        String admin = adminToken();
        // контекст и данные строк открыты только аудитору: идентификатор запроса в строке видит он
        String auditor = auditorToken();

        MvcResult list = mockMvc.perform(get("/api/user-activity?limit=5").header("Authorization", "Bearer " + auditor))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.data.items[0].schema_version").value(1))
                .andExpect(jsonPath("$.data.items[0].request_id").isNotEmpty()).andReturn();
        MvcResult summary = mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + auditor))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id")).andReturn();
        MvcResult export = mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + auditor))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id")).andReturn();

        awaitCount(UserActivityType.JOURNAL_ACCESSED, 2);
        awaitCount(UserActivityType.EXPORT, 1);
        List<UserActivityEventEntity> journalEvents = new java.util.ArrayList<>(events(UserActivityType.JOURNAL_ACCESSED));
        journalEvents.addAll(events(UserActivityType.EXPORT));
        assertThat(journalEvents).hasSize(3).allSatisfy(event -> {
            assertThat(event.getEntityType()).isEqualTo("user_activity");
            assertThat(event.getEntityId()).isEqualTo("user_activity");
            assertThat(event.getEntityTitleSnapshot()).isEqualTo("Activity journal");
        });
        // идентификатор в заголовке ответа — тот, под которым запрос записан
        UserActivityEventEntity accessed = byAction(journalEvents, "user_activity.list");
        assertThat(list.getResponse().getHeader("X-Request-Id")).isEqualTo(accessed.getRequestId());
        assertThat(byAction(journalEvents, "user_activity.summary").getRequestId())
                .isEqualTo(summary.getResponse().getHeader("X-Request-Id"));
        assertThat(byAction(journalEvents, "user_activity.export.csv").getRequestId())
                .isEqualTo(export.getResponse().getHeader("X-Request-Id"));

        // читатель без прав получает тот же идентификатор под своим отказом
        String reader = login(newUser(admin, null, "DEV"), PASSWORD);
        MvcResult denied = mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + reader))
                .andExpect(status().isForbidden()).andExpect(header().exists("X-Request-Id")).andReturn();
        awaitCount(UserActivityType.ACCESS_DENIED, 1);
        assertThat(events(UserActivityType.ACCESS_DENIED).get(0).getRequestId())
                .isEqualTo(denied.getResponse().getHeader("X-Request-Id"));

        String csv = export.getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<String> lines = csv.lines().toList();
        // колонка добавлена в конец: позиции прежних колонок не сдвинулись
        assertThat(lines.get(0).replace("\uFEFF", "").split(";")).contains("schema_version").endsWith("schema_version");
        assertThat(lines.get(1).split(";")).endsWith("1");
        assertThat(lines).hasSizeGreaterThanOrEqualTo(2);
        assertThat(lines.subList(1, lines.size())).allSatisfy(line -> assertThat(line.split(";")).endsWith("1"));
    }

    @Test
    void catalogueDraftDeletionAndLegacyDecisionNameTheEntryAndItsVersion() throws Exception {
        String admin = adminToken();
        String flowId = "flow-contract-" + UUID.randomUUID();
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("flow_id", flowId);
        flow.put("flow_yaml", draftFlowYaml(flowId));
        flow.put("resource_version", 0);
        flow.put("coding_agent", "stub");
        flow.put("team_code", "qa");
        flow.put("platform_code", "BACK");
        flow.put("tags", List.of());
        flow.put("flow_kind", "analysis");
        flow.put("risk_level", "low");
        flow.put("scope", "organization");
        flow.put("lifecycle_status", "ACTIVE");
        String version = data(mockMvc.perform(json(post("/api/flows/" + flowId + "/save"), admin)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .content(objectMapper.writeValueAsString(flow)))
                .andExpect(status().isOk()).andReturn()).path("version").asText();
        await(UserActivityType.USER_MUTATION, event -> "flows.save".equals(event.getAction()));

        mockMvc.perform(delete("/api/flows/{flowId}/versions/{version}/draft", flowId, version)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        // несуществующий навык: отказ остаётся в журнале с записью как объектом и версией как деталью
        String skillId = "skill-" + UUID.randomUUID();
        mockMvc.perform(post("/api/skills/{skillId}/versions/{version}/reject", skillId, "0.1")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().is4xxClientError());

        UserActivityEventEntity deleted = await(UserActivityType.USER_MUTATION,
                event -> "flows.versions.draft".equals(event.getAction()));
        assertThat(deleted.getResult().name()).isEqualTo("SUCCESS");
        assertThat(deleted.getEntityType()).isEqualTo("flow");
        assertThat(deleted.getEntityId()).isEqualTo(flowId);
        JsonNode deletedDetails = details(deleted);
        assertThat(deletedDetails.path("kind").asText()).isEqualTo("flow");
        assertThat(deletedDetails.path("version").asText()).isEqualTo(version);
        // содержимое удалённого черновика журнал не снимает
        assertThat(deletedDetails.has("before")).isFalse();
        assertThat(deleted.getDetailsJson()).doesNotContain("Contract Flow");

        UserActivityEventEntity legacy = await(UserActivityType.USER_MUTATION,
                event -> "skills.versions.reject".equals(event.getAction()));
        assertThat(legacy.getResult().name()).isEqualTo("FAILURE");
        assertThat(legacy.getEntityType()).isEqualTo("skill");
        assertThat(legacy.getEntityId()).isEqualTo(skillId);
        assertThat(details(legacy).path("version").asText()).isEqualTo("0.1");
        assertThat(details(legacy).path("kind").asText()).isEqualTo("skill");
        assertThat(details(legacy).path("decision").asText()).isEqualTo("REJECT");
    }

    // ---------- helpers ----------

    private JsonNode createScmProvider(String admin) throws Exception {
        String name = "Contract Provider " + UUID.randomUUID().toString().substring(0, 8);
        return data(mockMvc.perform(json(post("/api/settings/scm-providers"), admin)
                        .content(objectMapper.writeValueAsString(scmProvider(name, "git-bot"))))
                .andExpect(status().isCreated()).andReturn());
    }

    private static Map<String, Object> scmProvider(String name, String username) {
        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("name", name);
        provider.put("scm_provider", "github");
        provider.put("api_base_url", "https://github.example.com/api/v3");
        provider.put("username", username);
        provider.put("api_token", "first-secret");
        return provider;
    }

    private static Map<String, Object> mcpServer(String name, Map<String, Object> secret) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("connection", Map.of("type", "REMOTE_ENDPOINT", "url", "https://mcp.example.test/mcp"));
        config.put("environment", List.of(Map.of("name", "REGION", "value", secret)));
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("canonical_name", name);
        server.put("enabled", true);
        server.put("transport", "HTTP");
        server.put("config", config);
        return server;
    }

    private static Map<String, Object> mcpServerUpdated(String name, Map<String, Object> secret, long resourceVersion) {
        Map<String, Object> server = mcpServer(name, secret);
        server.put("resource_version", resourceVersion);
        return server;
    }

    private long setMcpEnabled(String admin, String serverId, boolean enabled, long resourceVersion) throws Exception {
        return data(mockMvc.perform(json(patch("/api/settings/mcp-servers/" + serverId + "/enabled"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", enabled, "resource_version", resourceVersion))))
                .andExpect(status().isOk()).andReturn()).path("resource_version").asLong();
    }

    /**
     * Значение расписания очистки, отличное от текущего: сохранение тогда меняет настройку,
     * каким бы ни был порядок тестов, разделяющих одну базу.
     */
    private String otherCleanupCron(String admin) throws Exception {
        String current = data(mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn()).path("workspace_cleanup_cron").asText();
        return "0 0 13 * * *".equals(current) ? "0 0 14 * * *" : "0 0 13 * * *";
    }

    private long resourceVersion(String path, String admin) throws Exception {
        return data(mockMvc.perform(get(path).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn()).path("resource_version").asLong();
    }

    private void enableViews(String admin) throws Exception {
        mockMvc.perform(json(patch("/api/settings/user-activity/user-view"), admin).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String adminToken() throws Exception {
        return login("admin", "admin");
    }

    /** Токен аудитора: чтение журнала с проверкой содержимого строк идёт от его имени. */
    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> {
            try {
                return login(JournalAuditor.USERNAME, JournalAuditor.PASSWORD);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private String newUser(String adminToken, String globalRole, String teamRole) throws Exception {
        String username = unique(globalRole == null ? "tm" : globalRole.toLowerCase(Locale.ROOT));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "User " + username.substring(username.length() - 10));
        body.put("password", PASSWORD);
        if (globalRole != null) {
            body.put("global_role", globalRole);
        } else {
            body.put("team_role", teamRole);
            body.put("team_id", DEFAULT_TEAM_ID);
        }
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
    }

    private Project project(String teamId) {
        Instant now = Instant.now();
        if (!DEFAULT_TEAM_ID.equals(teamId)) {
            teamRepository.save(Team.builder().id(UUID.fromString(teamId)).name("Contract team " + teamId.substring(0, 4))
                    .defaultTeam(false).status(TeamStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        }
        UUID projectId = UUID.randomUUID();
        Project project = Project.builder().id(projectId).name("Contract " + projectId.toString().substring(0, 6))
                .teamId(UUID.fromString(teamId)).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build();
        return projectRepository.save(project);
    }

    private static String draftFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Contract Flow
                description: Journal contract test
                status: draft
                start_node_id: done
                failure_node_id: done
                fail_on_missing_declared_output: false
                fail_on_missing_expected_mutation: false

                nodes:
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private JsonNode details(UserActivityEventEntity event) {
        try {
            return event.getDetailsJson() == null ? objectMapper.readTree("{}") : objectMapper.readTree(event.getDetailsJson());
        } catch (java.io.IOException unreadable) {
            throw new AssertionError("unreadable details of " + event.getAction(), unreadable);
        }
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Действия с заданным префиксом (`suffix` без точки — точное имя) над объектом, от нового к старому. */
    private List<UserActivityEventEntity> actionsOf(UserActivityType type, String prefix, String entityId) {
        return events(type).stream()
                .filter(event -> prefix.endsWith(".") ? event.getAction().startsWith(prefix)
                        : prefix.equals(event.getAction()))
                .filter(event -> entityId == null || entityId.equals(event.getEntityId())).toList();
    }

    private static UserActivityEventEntity byAction(List<UserActivityEventEntity> events, String action) {
        return events.stream().filter(event -> action.equals(event.getAction())).findFirst()
                .orElseThrow(() -> new AssertionError("event not found: " + action + " in "
                        + events.stream().map(UserActivityEventEntity::getAction).toList()));
    }

    private void awaitCount(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (events(type).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + events(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
    }

    private UserActivityEventEntity await(UserActivityType type, Predicate<UserActivityEventEntity> criteria)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> seen = List.of();
        while (System.nanoTime() < deadline) {
            seen = events(type);
            for (UserActivityEventEntity event : seen) {
                if (criteria.test(event)) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no " + type + " event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + seen.stream().map(event -> event.getAction() + "/" + event.getEntityType() + "/"
                        + event.getEntityId()).toList());
    }

    /** События пишутся после ответа, в очереди: прежде чем утверждать «события нет», очередь должна опустеть. */
    private static void settled() throws InterruptedException {
        Thread.sleep(700);
    }
}
