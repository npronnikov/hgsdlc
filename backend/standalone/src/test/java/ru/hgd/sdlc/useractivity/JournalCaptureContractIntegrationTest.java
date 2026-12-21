package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
 * обновление без изменения, замена секрета, объект просмотра и настройки, чтение журнала.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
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
        jdbcTemplate.update("DELETE FROM user_activity_events");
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
        assertThat(foreignObject.getErrorMessage()).isEqualTo("Access to an object of another team is denied");
        assertThat(details(foreignObject).path("reason").asText())
                .isEqualTo("Access to an object of another team is denied");
        assertThat(details(foreignObject).has("required_role")).isFalse();
        // отказ по пути проекта называет проект
        assertThat(foreignObject.getEntityType()).isEqualTo("project");
        assertThat(foreignObject.getEntityId()).isEqualTo(foreign.getId().toString());
        assertThat(foreignObject.getEntityTitleSnapshot()).isEqualTo(foreign.getName());
        assertThat(foreignObject.getProjectId()).isEqualTo(foreign.getId());
        assertThat(foreignObject.getStatusCode()).isEqualTo(404);

        UserActivityEventEntity ownerRestriction = byAction(denials, "projects.webhooks.outbound.create");
        assertThat(ownerRestriction.getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(ownerRestriction).path("required_role").asText()).isEqualTo(OPERATOR_OR_TEAM_MEMBER);
        // создание вложенного ресурса без своего идентификатора — отказ в проекте
        assertThat(ownerRestriction.getEntityType()).isEqualTo("project");
        assertThat(ownerRestriction.getEntityId()).isEqualTo(own.getId().toString());
        assertThat(ownerRestriction.getEntityTitleSnapshot()).isEqualTo(own.getName());

        assertThat(byAction(denials, "projects.create").getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(byAction(denials, "projects.create")).path("required_role").asText())
                .isEqualTo("ADMIN, FLOW_CONFIGURATOR");

        assertThat(byAction(denials, "user_activity.get").getErrorCode()).isEqualTo("access_denied_role");
        assertThat(details(byAction(denials, "user_activity.get")).path("required_role").asText())
                .isEqualTo("ADMIN, AUDITOR");

        UserActivityEventEntity auditor = byAction(denials, "http.get");
        assertThat(auditor.getErrorCode()).isEqualTo("access_denied");
        assertThat(details(auditor).path("required_role").asText()).isEqualTo(ANY_ROLE_BUT_AUDITOR);
        assertThat(auditor.getUserId()).isEqualTo(auditorName);
        // отказ до обработчика тоже возвращает идентификатор, под которым он записан
        assertThat(auditorDenied.getResponse().getHeader("X-Request-Id")).isEqualTo(auditor.getRequestId());

        UserActivityEventEntity urlRule = byAction(denials, "http.post");
        assertThat(urlRule.getErrorCode()).isEqualTo("access_denied");
        assertThat(urlRule.getErrorMessage()).isEqualTo("Access denied: an API key is required");
        assertThat(details(urlRule).path("required_role").asText()).isEqualTo("API_KEY");
    }

    @Test
    void successfulRequestThatChangedNothingIsNotJournaledWhileAFailedOneIs() throws Exception {
        String admin = adminToken();
        Project project = project(DEFAULT_TEAM_ID);

        // проект: то же описание — не изменение; устаревшая версия — неудачное изменение
        mockMvc.perform(json(patch("/api/projects/" + project.getId()), admin)
                        .content("{\"description\":\"Same description\",\"resource_version\":0}"))
                .andExpect(status().isOk());
        await(UserActivityType.USER_MUTATION, event -> "projects.update".equals(event.getAction())
                && project.getId().toString().equals(event.getEntityId()));
        mockMvc.perform(json(patch("/api/projects/" + project.getId()), admin)
                        .content(objectMapper.writeValueAsString(Map.of("description", "Same description",
                                "resource_version", resourceVersion("/api/projects/" + project.getId(), admin)))))
                .andExpect(status().isOk());
        mockMvc.perform(json(patch("/api/projects/" + project.getId()), admin)
                        .content("{\"description\":\"Same description\",\"resource_version\":100500}"))
                .andExpect(status().isConflict());

        // команда: создание называет команду, то же имя — не изменение
        String teamName = "Contract team " + UUID.randomUUID().toString().substring(0, 8);
        JsonNode team = data(mockMvc.perform(json(post("/api/admin/teams"), admin)
                        .content("{\"name\":\"" + teamName + "\"}"))
                .andExpect(status().isCreated()).andReturn());
        UserActivityEventEntity teamCreated = await(UserActivityType.USER_MUTATION,
                event -> "admin.teams.create".equals(event.getAction()));
        assertThat(teamCreated.getEntityType()).isEqualTo("team");
        assertThat(teamCreated.getEntityId()).isEqualTo(team.path("id").asText());
        assertThat(teamCreated.getEntityTitleSnapshot()).isEqualTo(teamName);
        mockMvc.perform(json(patch("/api/admin/teams/" + team.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(Map.of("name", teamName,
                                "resource_version", team.path("resource_version").asLong()))))
                .andExpect(status().isOk());

        // провайдер хранилища исходников без нового ключа: те же значения — не изменение
        JsonNode provider = createScmProvider(admin);
        String providerBody = objectMapper.writeValueAsString(scmProvider(provider.path("name").asText(), "git-bot"));
        mockMvc.perform(json(patch("/api/settings/scm-providers/" + provider.path("id").asText()), admin)
                        .content(providerBody))
                .andExpect(status().isOk());

        // сервер MCP из общих настроек: то же состояние — не изменение; включение и отключение — разные действия
        String serverName = "contract-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), admin)
                        .content(objectMapper.writeValueAsString(mcpServer(serverName, Map.of("kind", "PLAIN", "value", "eu")))))
                .andExpect(status().isCreated()).andReturn());
        // сохранение без изменения поднимает версию ресурса — событие всё равно не пишется
        JsonNode resaved = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + server.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(mcpServerUpdated(serverName,
                                Map.of("kind", "PLAIN", "value", "eu"), server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());

        String serverId = server.path("id").asText();
        long disabledVersion = setMcpEnabled(admin, serverId, false, resaved.path("resource_version").asLong());
        long enabledVersion = setMcpEnabled(admin, serverId, true, disabledVersion);
        // включить уже включённый сервер — запрос без изменения
        setMcpEnabled(admin, serverId, true, enabledVersion);

        // запрос-повтор идемпотентного сохранения настройки без изменения ничего не пишет
        String cron = otherCleanupCron(admin);
        mockMvc.perform(json(put("/api/settings/runtime"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", cron))))
                .andExpect(status().isOk());
        mockMvc.perform(json(put("/api/settings/runtime"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("workspace_cleanup_cron", cron))))
                .andExpect(status().isOk());

        settled();
        assertThat(events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "projects.update".equals(event.getAction()))
                .map(UserActivityEventEntity::getResult).toList())
                .containsExactlyInAnyOrder(ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS,
                        ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE);
        assertThat(events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> event.getAction().startsWith("admin.teams.")).map(UserActivityEventEntity::getAction))
                .containsExactly("admin.teams.create");
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> event.getAction().startsWith("settings.scm_providers.")).map(UserActivityEventEntity::getAction))
                .containsExactly("settings.scm_providers.create");
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> event.getAction().startsWith("settings.mcp_servers.")).map(UserActivityEventEntity::getAction))
                .containsExactlyInAnyOrder("settings.mcp_servers.create", "settings.mcp_servers.disable",
                        "settings.mcp_servers.enable");
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> "settings.runtime.update".equals(event.getAction())).count()).isEqualTo(1);
    }

    @Test
    void replacedSecretsAreJournaledAsAFactAndNeverAsAValue() throws Exception {
        String admin = adminToken();
        JsonNode provider = createScmProvider(admin);
        String rotated = "rotated-" + UUID.randomUUID();

        // изменён только ключ доступа: виден факт замены, не значение
        Map<String, Object> rotationRequest = scmProvider(provider.path("name").asText(), "git-bot");
        rotationRequest.put("api_token", rotated);
        mockMvc.perform(json(patch("/api/settings/scm-providers/" + provider.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(rotationRequest)))
                .andExpect(status().isOk());

        UserActivityEventEntity rotation = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.scm_providers.update".equals(event.getAction()));
        assertThat(details(rotation).path("key_replaced").asBoolean()).isTrue();
        assertThat(details(rotation).has("changes")).isFalse();
        assertThat(rotation.getDetailsJson() + rotation.getErrorMessage()).doesNotContain("first-secret").doesNotContain(rotated);
        assertThat(rotation.getEntityType()).isEqualTo("scm_provider");
        assertThat(rotation.getEntityTitleSnapshot()).isEqualTo(provider.path("name").asText());

        // сервер MCP: то же содержимое, секретное значение введено заново — замена названа фактом
        String serverName = "secret-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> secret = Map.of("kind", "SECRET", "value", "tok_live_" + UUID.randomUUID());
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), admin)
                        .content(objectMapper.writeValueAsString(mcpServer(serverName, secret))))
                .andExpect(status().isCreated()).andReturn());
        UserActivityEventEntity created = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.mcp_servers.create".equals(event.getAction()));
        // ссылка на секрет — не содержимое журнала: видно лишь, что значение секретного вида
        assertThat(created.getDetailsJson()).doesNotContain("tok_live_").doesNotContain("secret_id");
        assertThat(details(created).at("/created/config.environment/REGION/kind").asText()).isEqualTo("SECRET");
        mockMvc.perform(json(put("/api/settings/mcp-servers/" + server.path("id").asText()), admin)
                        .content(objectMapper.writeValueAsString(mcpServerUpdated(serverName, secret,
                                server.path("resource_version").asLong()))))
                .andExpect(status().isOk());

        UserActivityEventEntity resaved = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.mcp_servers.update".equals(event.getAction()));
        assertThat(details(resaved).path("key_replaced").asBoolean()).isTrue();
        assertThat(details(resaved).has("changes")).isFalse();
        assertThat(resaved.getDetailsJson()).doesNotContain("tok_live_").doesNotContain("secret_id");
    }

    @Test
    void apiKeyProjectListIsJournaledWithIdsAndASecondRevokeIsNotJournaled() throws Exception {
        String admin = adminToken();
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        JsonNode key = data(mockMvc.perform(json(post("/api/settings/api-keys"), admin)
                        .content(objectMapper.writeValueAsString(Map.of("name", "contract-" + UUID.randomUUID().toString().substring(0, 6),
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(first)))))
                .andExpect(status().isCreated()).andReturn()).path("key");
        await(UserActivityType.SECRET_VIEW, event -> "api_key.created".equals(event.getAction()));

        String projects = "/api/settings/api-keys/" + key.path("id").asText() + "/projects";
        // тот же список — не изменение
        mockMvc.perform(json(put(projects), admin).content("{\"allowed_project_ids\":[\"" + first + "\"]}"))
                .andExpect(status().isOk());
        // другой список того же размера — изменение, и видно какое
        mockMvc.perform(json(put(projects), admin).content("{\"allowed_project_ids\":[\"" + second + "\"]}"))
                .andExpect(status().isOk());
        // тот же список ещё раз — не изменение
        mockMvc.perform(json(put(projects), admin).content("{\"allowed_project_ids\":[\"" + second + "\"]}"))
                .andExpect(status().isOk());

        UserActivityEventEntity replaced = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.api_keys.projects".equals(event.getAction()));
        assertThat(details(replaced).at("/changes/allowed_projects/old").toString()).isEqualTo("[\"" + first + "\"]");
        assertThat(details(replaced).at("/changes/allowed_projects/new").toString()).isEqualTo("[\"" + second + "\"]");

        String revoke = "/api/settings/api-keys/" + key.path("id").asText() + "/revoke";
        mockMvc.perform(post(revoke).header("Authorization", "Bearer " + admin)).andExpect(status().isOk());
        mockMvc.perform(post(revoke).header("Authorization", "Bearer " + admin)).andExpect(status().isOk());

        settled();
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> "settings.api_keys.projects".equals(event.getAction())).count()).isEqualTo(1);
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> "settings.api_keys.revoke".equals(event.getAction())).count()).isEqualTo(1);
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
        assertThat(settings.getEntityTitleSnapshot()).isEqualTo("runtime");
        assertThat(details(settings).has("runtime.workspace_cleanup_cron")).isTrue();
    }

    /** Новая установка: строк настроек ещё нет, действует значение по умолчанию — его и меняет первое сохранение. */
    @Test
    void firstSaveOfTheRuntimeSettingsIsJournaledByWhatItReallyChanged() throws Exception {
        String admin = adminToken();
        String stored = "select setting_key, setting_value, updated_at, updated_by from system_settings where setting_key not like ? escape '!'";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(stored, "!_internal%");
        int defaultTimeout = data(mockMvc.perform(json(get("/api/settings/runtime"), admin)).andExpect(status().isOk())
                .andReturn()).path("ai_timeout_seconds").asInt();
        try {
            jdbcTemplate.update("delete from system_settings where setting_key not like ? escape '!'", "!_internal%");
            mockMvc.perform(json(put("/api/settings/runtime"), admin).content("{\"ai_timeout_seconds\":" + (defaultTimeout + 1) + "}"))
                    .andExpect(status().isOk());
            UserActivityEventEntity first = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                    event -> "settings.runtime.update".equals(event.getAction()));
            JsonNode changed = details(first).path("runtime.ai_timeout_seconds");
            assertThat(changed.path("old").asText()).isEqualTo(String.valueOf(defaultTimeout));
            assertThat(changed.path("new").asText()).isEqualTo(String.valueOf(defaultTimeout + 1));
            // строки, которых не было, появились — но значения остальных настроек не изменились
            assertThat(details(first).properties()).hasSize(1);

            // второе сохранение без изменения — события нет
            mockMvc.perform(json(put("/api/settings/runtime"), admin).content("{\"ai_timeout_seconds\":" + (defaultTimeout + 1) + "}"))
                    .andExpect(status().isOk());
            settled();
            assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                    .filter(event -> "settings.runtime.update".equals(event.getAction())).count()).isEqualTo(1);
        } finally {
            jdbcTemplate.update("delete from system_settings where setting_key not like ? escape '!'", "!_internal%");
            for (Map<String, Object> row : rows) {
                jdbcTemplate.update("insert into system_settings (setting_key, setting_value, updated_at, updated_by) values (?, ?, ?, ?)",
                        row.get("SETTING_KEY"), row.get("SETTING_VALUE"), row.get("UPDATED_AT"), row.get("UPDATED_BY"));
            }
        }
    }

    @Test
    void changeOfWhatTheJournalShowsOnlyBySizeIsStillAChange() throws Exception {
        String admin = adminToken();
        Project project = project(DEFAULT_TEAM_ID);
        String rules = "/api/projects/" + project.getId() + "/rules";

        mockMvc.perform(json(patch(rules), admin)
                        .content("{\"rules_bootstrap_markdown\":\"Use trunk-based flow\",\"resource_version\":0}"))
                .andExpect(status().isOk());
        UserActivityEventEntity set = await(UserActivityType.USER_MUTATION,
                event -> "projects.rules".equals(event.getAction()) && project.getId().toString().equals(event.getEntityId()));
        assertThat(details(set).at("/changes/rules_bootstrap_markdown_chars/old").asInt()).isZero();

        // текст той же длины: размер не меняется, изменение видно фактом, а не содержимым
        mockMvc.perform(json(patch(rules), admin).content(objectMapper.writeValueAsString(Map.of(
                        "rules_bootstrap_markdown", "Use trunk-based Flow",
                        "resource_version", resourceVersion("/api/projects/" + project.getId(), admin)))))
                .andExpect(status().isOk());
        // первое событие тоже несёт факт rules_changed: ждать нужно именно новое, пока писатель не догнал запрос
        UserActivityEventEntity edited = await(UserActivityType.USER_MUTATION, event ->
                "projects.rules".equals(event.getAction()) && !event.getId().equals(set.getId())
                        && event.getDetailsJson().contains("\"rules_changed\":true"));
        assertThat(details(edited).has("changes")).isFalse();
        assertThat(edited.getDetailsJson()).doesNotContain("trunk-based");

        // тот же текст — не изменение
        mockMvc.perform(json(patch(rules), admin).content(objectMapper.writeValueAsString(Map.of(
                        "rules_bootstrap_markdown", "Use trunk-based Flow",
                        "resource_version", resourceVersion("/api/projects/" + project.getId(), admin)))))
                .andExpect(status().isOk());

        settled();
        assertThat(events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "projects.rules".equals(event.getAction())).count()).isEqualTo(2);
    }

    @Test
    void viewsOfListsAndAdminSectionsNameWhatWasViewed() throws Exception {
        String admin = adminToken();
        enableViews(admin);
        awaitCount(UserActivityType.ADMIN_AUDIT_TOGGLED, 1);
        Project project = project(DEFAULT_TEAM_ID);
        // смотрит свой пользователь: повторные просмотры одного маршрута тем же человеком сливаются в окне
        String viewer = login(newUser(admin, null, "DEV"), PASSWORD);

        mockMvc.perform(get("/api/flows").header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());
        mockMvc.perform(get("/api/settings/mcp-servers").header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());
        mockMvc.perform(get("/api/projects/" + project.getId() + "/mcp-servers").header("Authorization", "Bearer " + viewer))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/projects/" + project.getId()).header("Authorization", "Bearer " + viewer)).andExpect(status().isOk());

        awaitCount(UserActivityType.USER_VIEW, 4);
        List<UserActivityEventEntity> views = events(UserActivityType.USER_VIEW);
        UserActivityEventEntity flows = byAction(views, "flows.get");
        assertThat(flows.getEntityType()).isEqualTo("flow");
        assertThat(flows.getEntityId()).isEqualTo("flows");
        assertThat(flows.getEntityTitleSnapshot()).isEqualTo("flows");
        assertThat(details(flows).path("view_kind").asText()).isEqualTo("resource");
        UserActivityEventEntity section = byAction(views, "settings.mcp_servers.get");
        assertThat(section.getEntityType()).isEqualTo("admin_section");
        assertThat(section.getEntityId()).isEqualTo("mcp-servers");
        assertThat(section.getEntityTitleSnapshot()).isEqualTo("mcp-servers");
        UserActivityEventEntity projectServers = byAction(views, "projects.mcp_servers");
        assertThat(projectServers.getEntityType()).isEqualTo("mcp_server");
        assertThat(projectServers.getEntityId()).isEqualTo("mcp-servers");
        assertThat(projectServers.getProjectId()).isEqualTo(project.getId());
        // просмотр одной записи называет её
        UserActivityEventEntity projectView = byAction(views, "projects.get");
        assertThat(projectView.getEntityId()).isEqualTo(project.getId().toString());
        assertThat(projectView.getEntityTitleSnapshot()).isEqualTo(project.getName());
    }

    @Test
    void journalReadsAndExportNameTheJournalCarryTheSchemaVersionAndReturnTheRequestId() throws Exception {
        String admin = adminToken();

        MvcResult list = mockMvc.perform(get("/api/user-activity?limit=5").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.data.items[0].schema_version").value(1))
                .andExpect(jsonPath("$.data.items[0].request_id").isNotEmpty()).andReturn();
        MvcResult summary = mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id")).andReturn();
        MvcResult export = mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + admin))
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
        assertThat(deleted.getEntityTitleSnapshot()).isEqualTo("Contract Flow");
        JsonNode deletedDetails = details(deleted);
        assertThat(deletedDetails.path("kind").asText()).isEqualTo("flow");
        assertThat(deletedDetails.path("version").asText()).isEqualTo(version);
        assertThat(deletedDetails.path("deleted").asBoolean()).isTrue();
        assertThat(deletedDetails.at("/before/name").asText()).isEqualTo("Contract Flow");
        assertThat(deletedDetails.at("/before/version").asText()).isEqualTo(version);
        assertThat(deletedDetails.at("/before/status").asText()).isEqualTo("DRAFT");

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

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return event.getDetailsJson() == null ? objectMapper.readTree("{}") : objectMapper.readTree(event.getDetailsJson());
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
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
