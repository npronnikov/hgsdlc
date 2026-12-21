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
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Сквозной сценарий журнала на H2: событие рождается в реальной точке захвата,
 * доходит до таблицы и возвращается API с правильной областью видимости.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivityJournalIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PROJECT_ID = "11111111-1111-1111-1111-111111111111";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";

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
    private AuditUserActivityProperties properties;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void successfulAndFailedLoginsAreRecordedWithFullClientAddress() throws Exception {
        String adminToken = adminToken();
        // X-Forwarded-For от адреса, не входящего в доверенные прокси, не учитывается
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", "JUnit/1")
                .header("X-Forwarded-For", "203.0.113.7")
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", "JUnit/1")
                .content(LOGIN_BODY.formatted("nobody-" + UUID.randomUUID(), "wrong-password")))
                .andExpect(status().isUnauthorized());
        awaitEvent(UserActivityType.LOGIN_FAILED, "auth.login", 1);

        JsonNode logins = data(list(adminToken, Map.of("user", "admin", "types", "LOGIN")));
        JsonNode login = logins.get("items").get(0);
        assertThat(login.get("user_id").asText()).isEqualTo("admin");
        assertThat(login.get("action").asText()).isEqualTo("auth.login");
        assertThat(login.get("result").asText()).isEqualTo("SUCCESS");
        assertThat(login.get("category").asText()).isEqualTo("auth");
        // IP хранится полностью — без обрезки октетов и без хеширования; адрес соединения,
        // а не подделанный заголовок
        assertThat(login.get("ip").asText()).isEqualTo("127.0.0.1");
        assertThat(login.get("user_agent").asText()).isEqualTo("JUnit/1");
        assertThat(login.get("http_path").asText()).isEqualTo("/api/auth/login");
        assertThat(login.get("http_method").asText()).isEqualTo("POST");
        assertThat(login.get("entity_type").asText()).isEqualTo("auth_session");
        assertThat(login.get("entity_id").asText()).isNotBlank();
        assertThat(login.has("details")).isFalse();
        // способ входа и сессия — каждое в своём поле
        assertThat(login.get("auth_method").asText()).isEqualTo("session");
        assertThat(login.get("session_id").asText()).isEqualTo(login.get("entity_id").asText());

        JsonNode failed = data(list(adminToken, Map.of("types", "LOGIN_FAILED")));
        assertThat(failed.get("items")).hasSize(1);
        JsonNode failure = failed.get("items").get(0);
        assertThat(failure.get("result").asText()).isEqualTo("DENIED");
        assertThat(failure.get("error_code").asText()).isEqualTo("invalid_credentials");
        // рядом с кодом — полный текст ошибки
        assertThat(failure.get("error_message").asText()).isEqualTo("Invalid credentials");
        // вход по паролю: способ входа известен и для неудачной попытки
        assertThat(failure.get("auth_method").asText()).isEqualTo("session");
        assertThat(failure.get("ip").asText()).isEqualTo("127.0.0.1");
        // пароль в событии нет ни в каком виде
        assertThat(failure.toString()).doesNotContain("wrong-password");
    }

    @Test
    void logoutIsRecorded() throws Exception {
        String token = login("admin", "admin");

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        awaitEvent(UserActivityType.LOGOUT, "auth.logout", 1);
        JsonNode items = data(list(login("admin", "admin"), Map.of("user", "admin", "types", "LOGOUT"))).get("items");
        assertThat(items.get(0).get("user_id").asText()).isEqualTo("admin");
    }

    @Test
    void mutationIsRecordedAfterResponseWithActionDerivedFromRoute() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);

        MvcResult result = mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"context_key\":\"overview\"}"))
                .andExpect(status().isOk()).andReturn();
        String conversationId = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText();

        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.create", 1);
        JsonNode items = data(list(adminToken(), Map.of("user", username, "types", "USER_MUTATION"))).get("items");
        assertThat(items).hasSize(1);
        JsonNode event = items.get(0);
        assertThat(event.get("action").asText()).isEqualTo("assistant.conversations.create");
        // коллекционный POST: идентификатор нового объекта есть только в ответе — он и попадает в событие
        assertThat(event.get("entity_type").asText()).isEqualTo("conversation");
        assertThat(event.get("entity_id").asText()).isEqualTo(conversationId);
        assertThat(event.get("result").asText()).isEqualTo("SUCCESS");
        assertThat(event.get("status_code").asInt()).isEqualTo(200);
        assertThat(event.get("ip").asText()).isEqualTo("127.0.0.1");
        assertThat(event.has("project_id")).isFalse();
    }

    @Test
    void deniedMutationIsRecordedAsAccessDeniedWithTheReason() throws Exception {
        String username = newUser(null, "DEV");
        String token = login(username, PASSWORD);

        mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        // отказ в доступе на чтение пишется тем же событием
        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        awaitEvent(UserActivityType.ACCESS_DENIED, "settings.runtime.update", 1);
        awaitEvent(UserActivityType.ACCESS_DENIED, "admin.users.get", 1);
        JsonNode items = data(list(adminToken(), Map.of("user", username, "types", "ACCESS_DENIED"))).get("items");
        assertThat(items).hasSize(2);
        JsonNode denied = items.get(1);
        assertThat(denied.get("result").asText()).isEqualTo("DENIED");
        assertThat(denied.get("status_code").asInt()).isEqualTo(403);
        assertThat(denied.get("details").get("resource").asText()).isEqualTo("/api/settings/runtime");
        assertThat(denied.get("error_message").asText()).isNotBlank();
        assertThat(items.get(0).get("action").asText()).isEqualTo("admin.users.get");
    }

    @Test
    void userManagementIsRecordedWithRoleTransition() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.created", 1);
        JsonNode created = data(list(adminToken(), Map.of("user", "admin", "types", "ADMIN_USER_CHANGED")));
        JsonNode createEvent = find(created.get("items"), "admin.user.created");
        assertThat(createEvent.get("entity_type").asText()).isEqualTo("user");
        assertThat(createEvent.get("entity_title").asText()).isEqualTo(username);
        assertThat(createEvent.get("details").get("global_role").asText()).isEqualTo("FLOW_CONFIGURATOR");

        JsonNode user = findUser(username);
        mockMvc.perform(patch("/api/admin/users/" + user.get("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("team_role", "DEV", "team_id", DEFAULT_TEAM_ID))))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.ADMIN_ROLE_CHANGED, "admin.user.role_changed", 1);
        JsonNode items = data(list(adminToken(), Map.of("types", "ADMIN_ROLE_CHANGED"))).get("items");
        JsonNode roles = find(items, "admin.user.role_changed");
        assertThat(roles.get("user_id").asText()).isEqualTo("admin");
        assertThat(roles.get("entity_title").asText()).isEqualTo(username);
        assertThat(roles.get("details").get("global_role").get("old").asText()).isEqualTo("FLOW_CONFIGURATOR");
        assertThat(roles.get("details").get("global_role").get("new").isNull()).isTrue();
        assertThat(roles.get("details").get("team_role").get("old").isNull()).isTrue();
        assertThat(roles.get("details").get("team_role").get("new").asText()).isEqualTo("DEV");

        // состав команды — отдельное событие: команда, логин сотрудника, роль до и после
        JsonNode membership = find(items, "teams.member_added");
        assertThat(membership.get("entity_type").asText()).isEqualTo("team");
        assertThat(membership.get("entity_id").asText()).isEqualTo(DEFAULT_TEAM_ID.toString());
        assertThat(membership.get("entity_title").asText()).isEqualTo("Default Team");
        assertThat(membership.get("user_id").asText()).isEqualTo("admin");
        assertThat(membership.get("details").get("object_login").asText()).isEqualTo(username);
        assertThat(membership.get("details").get("team").get("new").asText()).isEqualTo("Default Team");
        assertThat(membership.get("details").get("team_role").get("new").asText()).isEqualTo("DEV");
    }

    @Test
    void changeOfAProjectCarriesOldAndNewValues() throws Exception {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Alpha").description("unchanged")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());

        mockMvc.perform(patch("/api/projects/" + projectId)
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Beta", "resource_version", 0))))
                .andExpect(status().isOk());

        UserActivityEventEntity event = awaitEntityEvent(projectId);
        assertThat(event.getAction()).isEqualTo("projects.update");
        assertThat(event.getEntityType()).isEqualTo("project");
        assertThat(event.getEntityTitleSnapshot()).isEqualTo("Beta");
        assertThat(event.getProjectId()).isEqualTo(projectId);
        JsonNode changes = objectMapper.readTree(event.getDetailsJson()).get("changes");
        assertThat(changes.get("name").get("old").asText()).isEqualTo("Alpha");
        assertThat(changes.get("name").get("new").asText()).isEqualTo("Beta");
        // ничего не изменилось — чего не было в разнице, того нет и в событии
        assertThat(changes.has("description")).isFalse();
    }

    @Test
    void apiKeyCreationIsRecordedAsSecretViewWithoutTheKeyValue() throws Exception {
        String keyName = "ci-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult result = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", keyName,
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(PROJECT_ID)))))
                .andExpect(status().isCreated()).andReturn();
        String plaintext = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("api_key").asText();

        awaitEvent(UserActivityType.SECRET_VIEW, "api_key.created", 1);
        JsonNode event = data(list(adminToken(), Map.of("types", "SECRET_VIEW"))).get("items").get(0);
        assertThat(event.get("entity_type").asText()).isEqualTo("api_key");
        assertThat(event.get("entity_title").asText()).isEqualTo(keyName);
        assertThat(event.toString()).doesNotContain(plaintext);
    }

    @Test
    void apiKeyUseIsRecordedOncePerCoalesceWindow() throws Exception {
        String plaintext = createApiKey("ci-window");
        awaitEvent(UserActivityType.SECRET_VIEW, "api_key.created", 1);

        callWithApiKey(plaintext);
        callWithApiKey(plaintext);

        awaitEvent(UserActivityType.API_KEY_USED, "api_key.authenticated", 1);
        Thread.sleep(400);
        assertThat(eventsOf(UserActivityType.API_KEY_USED)).hasSize(1);
        JsonNode event = data(list(adminToken(), Map.of("types", "API_KEY_USED"))).get("items").get(0);
        assertThat(event.get("user_id").asText()).isEqualTo("admin");
        assertThat(event.get("on_behalf_of").asText()).isEqualTo("api_key:ci-window");
        // у запроса по ключу нет сессии входа: в её роли — идентификатор самого ключа
        assertThat(event.get("auth_method").asText()).isEqualTo("api_key");
        assertThat(event.get("session_id").asText()).isEqualTo(event.get("entity_id").asText());
        assertThat(event.get("ip").asText()).isEqualTo("127.0.0.1");
    }

    @Test
    void settingsToggleAppliesImmediatelyAndIsAudited() throws Exception {
        JsonNode settings = data(mockMvc.perform(get("/api/settings/user-activity")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        assertThat(settings).hasSize(10);
        JsonNode defaultAssistant = findCategory(settings, "assistant");
        assertThat(defaultAssistant.get("enabled").asBoolean()).isTrue();
        assertThat(defaultAssistant.get("retention_days").asInt()).isEqualTo(365);
        assertThat(defaultAssistant.get("enabled_overridden").asBoolean()).isFalse();
        assertThat(defaultAssistant.get("capture_available").asBoolean()).isTrue();
        // обязательные категории задаёт конфигурация развёртывания; тестовый профиль снимает политику по умолчанию
        assertThat(defaultAssistant.get("mandatory").asBoolean()).isFalse();
        assertThat(findCategory(settings, "auth").get("retention_days").asInt()).isEqualTo(365);

        JsonNode updated = data(mockMvc.perform(patch("/api/settings/user-activity/assistant")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"retention_days\":45}"))
                .andExpect(status().isOk()));
        assertThat(updated.get("key").asText()).isEqualTo("assistant");
        assertThat(updated.get("enabled").asBoolean()).isFalse();
        assertThat(updated.get("retention_days").asInt()).isEqualTo(45);
        assertThat(updated.get("enabled_overridden").asBoolean()).isTrue();
        assertThat(updated.get("retention_overridden").asBoolean()).isTrue();

        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.updated", 1);
        JsonNode event = data(list(adminToken(), Map.of("types", "ADMIN_AUDIT_TOGGLED"))).get("items").get(0);
        assertThat(event.get("user_id").asText()).isEqualTo("admin");
        assertThat(event.get("details").get("category").asText()).isEqualTo("assistant");
        assertThat(event.get("details").get("changes").get("enabled").get("old").asBoolean()).isTrue();
        assertThat(event.get("details").get("changes").get("enabled").get("new").asBoolean()).isFalse();

        // значение хранится в system_settings и переживает перезапуск
        assertThat(jdbcTemplate.queryForObject(
                "SELECT setting_value FROM system_settings WHERE setting_key = 'audit.user_activity.events.assistant.enabled'",
                String.class)).isEqualTo("false");
        JsonNode reread = findCategory(data(mockMvc.perform(get("/api/settings/user-activity")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())), "assistant");
        assertThat(reread.get("enabled").asBoolean()).isFalse();
    }

    @Test
    void pageViewsAreOffWhileTheDeploymentKeepsThemOffAndAreRecordedAsFactsOnceEnabled() throws Exception {
        // тестовый профиль снимает политику по умолчанию (там просмотры включены): выключены они здесь только настройкой
        JsonNode pageViews = findCategory(data(mockMvc.perform(get("/api/settings/user-activity")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())), "user_view");
        assertThat(pageViews.get("capture_available").asBoolean()).isTrue();
        assertThat(pageViews.get("enabled").asBoolean()).isFalse();

        mockMvc.perform(patch("/api/settings/user-activity/user-view")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/settings/mcp-servers").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.USER_VIEW, "settings.mcp_servers.get", 1);
        UserActivityEventEntity view = eventsOf(UserActivityType.USER_VIEW).get(0);
        JsonNode details = objectMapper.readTree(view.getDetailsJson());
        assertThat(view.getUserId()).isEqualTo("admin");
        assertThat(view.getEntityType()).isEqualTo("admin_section");
        assertThat(details.get("view_kind").asText()).isEqualTo("admin_section");
        assertThat(details.get("section").asText()).isEqualTo("mcp-servers");
        // факт без содержимого: вид, раздел, число записей и, если у записей есть идентификаторы, они сами — ни настроек, ни ключей
        assertThat(details.fieldNames()).toIterable().contains("view_kind", "section", "records_number")
                .isSubsetOf("view_kind", "section", "records_number", "shown_ids");
    }

    @Test
    void viewOpenedWhileTheCategoryIsOffDoesNotSwallowTheFirstViewAfterItIsEnabled() throws Exception {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Viewed")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        // категория выключена политикой тестового профиля: просмотр не записывается
        mockMvc.perform(get("/api/projects/" + projectId).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/settings/user-activity/user-view")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/projects/" + projectId).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.USER_VIEW, "projects.get", 1);
        UserActivityEventEntity view = eventsOf(UserActivityType.USER_VIEW).get(0);
        assertThat(view.getEntityId()).isEqualTo(projectId.toString());
        // первое открытие после включения записано и не приписывает себе просмотры выключенной категории
        assertThat(view.getCoalesceCount()).isEqualTo(1);
    }

    @Test
    void readingTheJournalIsAuditedWithTheQuery() throws Exception {
        mockMvc.perform(get("/api/user-activity").param("types", "LOGIN")
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.list", 1);
        UserActivityEventEntity access = eventsOf(UserActivityType.JOURNAL_ACCESSED).get(0);
        JsonNode accessDetails = objectMapper.readTree(access.getDetailsJson());
        assertThat(access.getUserId()).isEqualTo("admin");
        assertThat(access.getEntityType()).isEqualTo("user_activity");
        assertThat(accessDetails.get("types").asText()).isEqualTo("LOGIN");
        assertThat(accessDetails.get("records_number").asInt()).isGreaterThanOrEqualTo(1);
        // обращение к журналу не считается просмотром ресурса
        assertThat(eventsOf(UserActivityType.USER_VIEW)).isEmpty();
    }

    // список называет идентификаторы показанных записей — те же, что вернул API; содержимого записей нет
    @Test
    void listOfProjectsNamesTheShownProjects() throws Exception {
        String admin = adminToken();
        long before = maxSeq();
        mockMvc.perform(patch("/api/settings/user-activity/user-view")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(get("/api/projects")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn();
        List<String> ids = new ArrayList<>();
        String firstProjectName = null;
        for (JsonNode item : objectMapper.readTree(result.getResponse().getContentAsString()).path("data")) {
            ids.add(item.path("id").asText());
            firstProjectName = item.path("name").asText();
        }

        UserActivityEventEntity view = awaitNewListEvent("projects.get", "projects", before);
        JsonNode details = objectMapper.readTree(view.getDetailsJson());
        assertThat(details.path("records_number").asInt()).isEqualTo(ids.size());
        assertThat(details.path("shown_ids")).extracting(JsonNode::asText).containsExactlyElementsOf(ids);
        // содержимое показанных записей — названия, описания — в событие не попадает
        assertThat(view.getDetailsJson()).doesNotContain(firstProjectName);
    }

    // чтение журнала называет номера показанных строк; дозагрузка (больше строк) видна отдельным событием
    @Test
    void readingTheJournalNamesTheShownRowsAndLoadingMoreIsAnotherEvent() throws Exception {
        String admin = adminToken();
        // в журнале хватает строк для второй страницы: два обращения к журналу уже оставили в нём строки
        mockMvc.perform(get("/api/user-activity").param("limit", "1").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        long before = maxSeq();
        org.springframework.test.web.servlet.MvcResult first = mockMvc.perform(get("/api/user-activity").param("limit", "1")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(first.getResponse().getContentAsString()).path("data").path("next_cursor").isTextual()).isTrue();
        String cursor = objectMapper.readTree(first.getResponse().getContentAsString()).path("data").path("next_cursor").asText();
        mockMvc.perform(get("/api/user-activity").param("limit", "3").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        // «Показать ещё»: страница по курсору — отдельное событие с фактом страницы
        mockMvc.perform(get("/api/user-activity").param("limit", "1").param("cursor", cursor)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        List<UserActivityEventEntity> reads = new ArrayList<>(awaitNewEvents("user_activity.list", before, 3));
        reads.sort(java.util.Comparator.comparing(UserActivityEventEntity::getSeq));
        List<JsonNode> shown = new ArrayList<>();
        for (UserActivityEventEntity read : reads) {
            JsonNode details = objectMapper.readTree(read.getDetailsJson());
            // первая страница — без факта страницы, дозагрузка по курсору — с ним
            assertThat(details.path("next_page").asBoolean(false)).isEqualTo(reads.indexOf(read) == 2);
            JsonNode ids = details.path("shown_ids");
            assertThat(ids.isArray()).isTrue();
            assertThat(ids).hasSize(details.path("records_number").asInt());
            assertThat(read.getDetailsJson()).doesNotContain("[truncated]");
            shown.add(ids);
        }
        // первая выборка — одна строка; дозагрузка просит три; страница по курсору — снова одна, уже другая
        assertThat(shown.get(0)).hasSize(1);
        assertThat(shown.get(1).size()).isGreaterThan(1).isLessThanOrEqualTo(3);
        assertThat(shown.get(2)).hasSize(1).isNotEqualTo(shown.get(0));
        for (JsonNode ids : shown) {
            for (JsonNode id : ids) {
                assertThat(id.asText()).matches("\\d+");
            }
        }
    }

    @Test
    void disabledCategoryStopsRecordingUntilReEnabled() throws Exception {
        mockMvc.perform(patch("/api/settings/user-activity/user-mutation")
                .header("Authorization", "Bearer " + adminToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        String token = login(newUser("FLOW_CONFIGURATOR", null), PASSWORD);
        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.updated", 1);

        createConversation(token);
        Thread.sleep(700);
        assertThat(eventsOf(UserActivityType.USER_MUTATION)).isEmpty();
        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        assertThat(summary.get("disabled_categories").toString()).contains("user_mutation");

        mockMvc.perform(patch("/api/settings/user-activity/user-mutation")
                .header("Authorization", "Bearer " + adminToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        createConversation(token);

        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.create", 1);
    }

    @Test
    void settingsAreManagedByAdminsOnly() throws Exception {
        // настройки событий журнала видит и меняет только администратор: ни оператор, ни аудитор, ни обычный пользователь
        for (String token : List.of(login(newUser("FLOW_CONFIGURATOR", null), PASSWORD),
                login(newUser("AUDITOR", null), PASSWORD), login(newUser(null, "DEV"), PASSWORD))) {
            mockMvc.perform(get("/api/settings/user-activity").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(patch("/api/settings/user-activity/auth")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(patch("/api/settings/user-activity/auth")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"retention_days\":0}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/settings/user-activity/no-such-type")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void auditorSeesWholeJournalAndNothingElse() throws Exception {
        String auditor = newUser("AUDITOR", null);
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk());
        String auditorToken = login(auditor, PASSWORD);
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);

        JsonNode me = data(mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk()));
        assertThat(me.get("permissions").get("user_activity_view").asBoolean()).isTrue();
        assertThat(me.get("permissions").get("catalog_view").asBoolean()).isFalse();
        assertThat(me.get("permissions").get("settings_edit").asBoolean()).isFalse();
        assertThat(me.get("globalRole").asText()).isEqualTo("AUDITOR");

        JsonNode page = data(mockMvc.perform(get("/api/user-activity")
                .param("user", "admin").param("types", "LOGIN")
                .header("Authorization", "Bearer " + auditorToken)).andExpect(status().isOk()));
        assertThat(page.get("items").get(0).get("user_id").asText()).isEqualTo("admin");
        assertThat(page.get("items").get(0).get("ip").asText()).isEqualTo("127.0.0.1");

        JsonNode catalog = data(mockMvc.perform(get("/api/auth/role-catalog")
                .header("Authorization", "Bearer " + auditorToken)).andExpect(status().isOk()));
        assertThat(catalog.get("assignments").get("human_input_roles").toString()).doesNotContain("AUDITOR");
        assertThat(catalog.get("roles").toString()).contains("AUDITOR");

        // всё, что вне журнала и входа, аудитору закрыто на уровне API
        for (String path : List.of("/api/projects", "/api/overview", "/api/settings/runtime", "/api/settings/user-activity",
                "/api/admin/users", "/api/analytics/overview", "/api/run-schedules")) {
            mockMvc.perform(get(path).header("Authorization", "Bearer " + auditorToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(path).header("Authorization", "Bearer " + auditorToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
        }

        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());
    }

    @Test
    void regularUserIsNotAllowedToTheJournal() throws Exception {
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk());
        String token = login(newUser(null, "DEV"), PASSWORD);

        // обычный пользователь не видит ничего связанного с журналом: ни списка, ни сводки, ни выгрузки
        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity").param("user", "admin").param("types", "LOGIN,SECRET_VIEW")
                .header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        // при этом его собственный вход по-прежнему попадает в журнал — его видит администратор
        awaitEvent(UserActivityType.LOGIN, "auth.login", 2);
    }

    @Test
    void exportWritesCsvAndRecordsExportEvent() throws Exception {
        String adminToken = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);

        MvcResult result = mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn();

        assertThat(result.getResponse().getContentType()).startsWith("text/csv");
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"user-activity.csv\"");
        // заголовки говорят, сколько строк вынесено и уложилась ли выгрузка в предел
        assertThat(result.getResponse().getHeader("X-Export-Rows")).isEqualTo("1");
        assertThat(result.getResponse().getHeader("X-Export-Truncated")).isEqualTo("false");
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFoccurred_at;seq;user_id;username_snapshot;event_type");
        assertThat(csv).contains("admin;Admin;LOGIN;auth;auth.login");
        assertThat(csv).doesNotContain("password");

        // выгрузка записывается через очередь — событие появляется не сразу после ответа
        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 1);
        JsonNode export = data(list(adminToken, Map.of("types", "EXPORT"))).get("items").get(0);
        assertThat(export.get("action").asText()).isEqualTo("user_activity.export.csv");
        assertThat(export.get("details").get("rows").asInt()).isEqualTo(1);
        assertThat(export.get("details").get("format").asText()).isEqualTo("csv");
    }

    // выгрузка обрезана по пределу: это сказано в заголовках ответа, а не только в событии журнала
    @Test
    void exportOverTheLimitReportsItsRowCountAndTruncationInHeaders() throws Exception {
        String adminToken = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
        List<UUID> rows = new java.util.ArrayList<>();
        for (int i = 0; i <= UserActivityQueryService.EXPORT_LIMIT; i++) {
            rows.add(UUID.randomUUID());
        }
        jdbcTemplate.batchUpdate("""
                        INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)
                        VALUES (?, now(), 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS', 1)
                        """, rows, 1_000, (statement, id) -> statement.setObject(1, id));

        MvcResult result = mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn();

        assertThat(result.getResponse().getHeader("X-Export-Rows"))
                .isEqualTo(Integer.toString(UserActivityQueryService.EXPORT_LIMIT));
        assertThat(result.getResponse().getHeader("X-Export-Truncated")).isEqualTo("true");
        // строк в файле ровно столько, сколько названо в заголовке, плюс строка заголовка CSV
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.split("\r?\n", -1)).filteredOn(line -> !line.isBlank()).hasSize(UserActivityQueryService.EXPORT_LIMIT + 1);
    }

    @Test
    void cursorPaginationWalksNewestFirstWithoutDuplicates() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);
        renameConversation(token, createConversation(token), "first");
        renameConversation(token, createConversation(token), "second");
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.rename", 2);

        JsonNode first = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("limit", "1")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        assertThat(first.get("items")).hasSize(1);
        assertThat(first.get("next_cursor").isTextual()).isTrue();
        JsonNode second = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("limit", "1")
                .param("cursor", first.get("next_cursor").asText())
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.has("next_cursor")).isFalse();
        assertThat(second.get("items").get(0).get("seq").asLong())
                .isLessThan(first.get("items").get(0).get("seq").asLong());
        assertThat(second.get("items").get(0).get("entity_id").asText())
                .isNotEqualTo(first.get("items").get(0).get("entity_id").asText());

        mockMvc.perform(get("/api/user-activity").param("cursor", "garbage")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user-activity").param("types", "NOT_A_TYPE")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user-activity")).andExpect(status().isUnauthorized());
    }

    @Test
    void listFiltersByTimeWindowTextSearchAndEntity() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);
        renameConversation(token, createConversation(token), "renamed");
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.rename", 1);
        JsonNode event = data(list(adminToken(), Map.of("user", username, "types", "USER_MUTATION"))).get("items").get(0);

        String from = Instant.now().minusSeconds(60).toString();
        String to = Instant.now().plusSeconds(60).toString();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("from", from).param("to", to)
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items").size())
                .isGreaterThan(0);
        assertThat(data(mockMvc.perform(get("/api/user-activity")
                .param("from", Instant.now().plusSeconds(3600).toString())
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items")).isEmpty();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("q", "assistant.conversations.rename")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items")).isNotEmpty();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("q", "no-such-thing-xyz")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items")).isEmpty();
        JsonNode byEntity = data(mockMvc.perform(get("/api/user-activity")
                .param("entity_type", "conversation").param("entity_id", event.get("entity_id").asText())
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        // история одной сущности: и создание (идентификатор взят из ответа), и переименование
        assertThat(byEntity.get("items")).hasSize(2);
        assertThat(byEntity.get("items").findValuesAsText("action"))
                .containsExactlyInAnyOrder("assistant.conversations.create", "assistant.conversations.rename");
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("result", "DENIED")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items"))
                .allSatisfy(item -> assertThat(item.get("result").asText()).isEqualTo("DENIED"));
        mockMvc.perform(get("/api/user-activity").param("result", "WHATEVER")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user-activity").param("from", "yesterday")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
    }

    @Test
    void streamingAssistantRequestIsRecordedLikeTheNonStreamingOne() throws Exception {
        String token = login("admin", "admin");
        String conversationId = createConversation(token);
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.create", 1);

        MvcResult opened = mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/chat/stream")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        // ход завершается ошибкой запуска агента: запрос всё равно записывается
        mockMvc.perform(asyncDispatch(opened)).andExpect(status().isOk());

        awaitEvent(UserActivityType.ASSISTANT_REQUEST, "assistant.request", 1);
        UserActivityEventEntity streamed = eventsOf(UserActivityType.ASSISTANT_REQUEST).get(0);
        assertThat(streamed.getUserId()).isEqualTo("admin");
        assertThat(streamed.getHttpPath()).isEqualTo("/api/assistant/conversations/" + conversationId + "/chat/stream");
        assertThat(streamed.getHttpMethod()).isEqualTo("POST");
        JsonNode details = objectMapper.readTree(streamed.getDetailsJson());
        assertThat(details.get("stream").asBoolean()).isTrue();
        // текст запроса в журнале нет
        assertThat(streamed.getDetailsJson()).doesNotContain("hello");
    }

    @Test
    void rejectedAttemptToDisableAMandatoryCategoryStaysInTheJournal() throws Exception {
        properties.setMandatoryCategories(List.of(ActivityCategory.AUTH));
        try {
            mockMvc.perform(patch("/api/settings/user-activity/auth")
                            .header("Authorization", "Bearer " + adminToken())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isBadRequest());
        } finally {
            // контекст общий с другими тестами: политика развёртывания возвращается как была
            properties.setMandatoryCategories(List.of());
            eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        }

        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.rejected", 1);
        UserActivityEventEntity rejected = eventsOf(UserActivityType.ADMIN_AUDIT_TOGGLED).get(0);
        JsonNode details = objectMapper.readTree(rejected.getDetailsJson());
        assertThat(rejected.getUserId()).isEqualTo("admin");
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rejected.getErrorCode()).isEqualTo("policy_violation");
        assertThat(details.get("category").asText()).isEqualTo("auth");
        assertThat(details.get("requested").get("enabled").asText()).isEqualTo("false");
        // настройка не изменилась, и категория продолжает писаться
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM system_settings WHERE setting_key = 'audit.user_activity.events.auth.enabled'",
                Integer.class)).isZero();
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk());
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
    }

    @Test
    void rejectedChangeOfRetentionOutsideTheAllowedRangeIsJournaled() throws Exception {
        mockMvc.perform(patch("/api/settings/user-activity/assistant")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"retention_days\":3651}"))
                .andExpect(status().isBadRequest());

        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.rejected", 1);
        UserActivityEventEntity rejected = eventsOf(UserActivityType.ADMIN_AUDIT_TOGGLED).get(0);
        JsonNode details = objectMapper.readTree(rejected.getDetailsJson());
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rejected.getErrorCode()).isEqualTo("invalid_value");
        assertThat(details.get("category").asText()).isEqualTo("assistant");
        assertThat(details.get("requested").get("retention_days").asText()).isEqualTo("3651");
    }

    @Test
    void journalEventsAboutItselfAreNotSwitchedOffByTheCategorySwitches() throws Exception {
        String token = adminToken();
        for (String category : List.of("export", "admin")) {
            mockMvc.perform(patch("/api/settings/user-activity/" + category)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isOk());
        }
        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.updated", 2);

        mockMvc.perform(get("/api/user-activity").param("types", "LOGIN")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        // переключение самого журнала записывается и при выключенной категории admin
        mockMvc.perform(patch("/api/settings/user-activity/assistant")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"retention_days\":100}"))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.list", 1);
        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 1);
        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.updated", 3);
    }

    @Test
    void exportEventNamesTheFiltersAndTheRestItemCarriesTheRequestId() throws Exception {
        String token = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
        Instant from = Instant.parse("2020-01-01T00:00:00Z");

        mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN").param("q", "secret-value-123")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        MvcResult exported = mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN")
                        .param("user", "admin").param("from", from.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        String csv = exported.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFoccurred_at;seq;user_id;username_snapshot;event_type");
        assertThat(csv.split("\r\n")[0]).contains(";request_id;session_id;");
        assertThat(csv).doesNotContain("secret-value-123");

        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 2);
        // новое событие выгрузки — первое в списке
        UserActivityEventEntity export = eventsOf(UserActivityType.EXPORT).get(0);
        JsonNode details = objectMapper.readTree(export.getDetailsJson());
        assertThat(details.get("rows").asInt()).isEqualTo(1);
        assertThat(details.get("truncated").asBoolean()).isFalse();
        assertThat(details.get("filters").path("types").asText()).isEqualTo("LOGIN");
        assertThat(details.get("filters").path("user").asText()).isEqualTo("admin");
        assertThat(details.get("filters").path("from").asText()).isEqualTo(from.toString());

        // поисковую строку журнал не хранит — только её длину
        UserActivityEventEntity searched = eventsOf(UserActivityType.EXPORT).get(1);
        JsonNode searchedDetails = objectMapper.readTree(searched.getDetailsJson());
        assertThat(searchedDetails.get("rows").asInt()).isZero();
        assertThat(searchedDetails.get("filters").path("q_length").asInt()).isEqualTo(16);
        assertThat(searched.getDetailsJson()).doesNotContain("secret-value-123");
        assertThat(eventsOf(UserActivityType.EXPORT)).hasSize(2);

        JsonNode login = data(mockMvc.perform(get("/api/user-activity").param("types", "LOGIN")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk())).get("items").get(0);
        assertThat(login.get("request_id").asText()).isNotBlank();
        assertThat(login.get("request_id").asText()).hasSize(36);
    }

    @Test
    void readingTheSummaryIsJournaledAndTheSearchStringStaysOutOfTheJournal() throws Exception {
        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        // потери и дописанные повтором разведены: карточка не смешивает их
        assertThat(summary.get("failed_writes").asInt()).isZero();
        assertThat(summary.get("lost_writes").asInt()).isZero();
        mockMvc.perform(get("/api/user-activity").param("q", "secret-value-123")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk());

        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.summary", 1);
        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.list", 1);
        UserActivityEventEntity access = eventsOf(UserActivityType.JOURNAL_ACCESSED).stream()
                .filter(event -> "user_activity.list".equals(event.getAction())).findFirst().orElseThrow();
        JsonNode details = objectMapper.readTree(access.getDetailsJson());
        assertThat(details.get("q_length").asInt()).isEqualTo(16);
        assertThat(details.has("q")).isFalse();
        assertThat(eventsOf(UserActivityType.JOURNAL_ACCESSED).toString()).doesNotContain("secret-value-123");
    }

    @Test
    void rejectedApiKeyCreationIsJournaled() throws Exception {
        String keyName = "rejected-" + UUID.randomUUID().toString().substring(0, 6);
        mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", keyName,
                                // срок в прошлом: проверка отклоняет запрос
                                "expires_at", Instant.now().minusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(PROJECT_ID)))))
                .andExpect(status().isBadRequest());

        awaitEvent(UserActivityType.SECRET_VIEW, "api_key.create_failed", 1);
        UserActivityEventEntity rejected = eventsOf(UserActivityType.SECRET_VIEW).get(0);
        assertThat(rejected.getUserId()).isEqualTo("admin");
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(rejected.getEntityTitleSnapshot()).isEqualTo(keyName);
        assertThat(rejected.getErrorMessage()).isEqualTo("expires_at must be a future timestamp");
        assertThat(eventsOf(UserActivityType.SECRET_VIEW)).hasSize(1);
    }

    @Test
    void blockingAUserAndChangingPasswordSayHowManySessionsWereTerminated() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        login(username, PASSWORD);
        login(username, PASSWORD);
        JsonNode user = findUser(username);

        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.blocked", 1);
        UserActivityEventEntity blocked = eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> "admin.user.blocked".equals(event.getAction())).findFirst().orElseThrow();
        JsonNode changes = objectMapper.readTree(blocked.getDetailsJson());
        assertThat(changes.path("enabled").path("new").asBoolean()).isFalse();
        // блокировка прервала оба входа пользователя
        assertThat(changes.path("sessions_terminated").asInt()).isEqualTo(2);
        // вход заблокированной учётной записи не даёт сессии
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted(username, PASSWORD))).andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        login(username, PASSWORD);
        awaitEvent(UserActivityType.LOGIN, "auth.login", 3);
        mockMvc.perform(put("/api/admin/users/" + user.path("id").asText() + "/password")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "x\"}"))
                .andExpect(status().isNoContent());

        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.password_changed", 1);
        UserActivityEventEntity changed = eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> "admin.user.password_changed".equals(event.getAction())).findFirst().orElseThrow();
        assertThat(objectMapper.readTree(changed.getDetailsJson()).path("sessions_terminated").asInt()).isEqualTo(1);
        assertThat(changed.getDetailsJson()).doesNotContain("password123x");
    }

    @Test
    void forcedTerminationOfSessionsLeavesOneEventPerOperation() throws Exception {
        String adminToken = adminToken();
        // блокировка: у пользователя два входа
        String blockedUsername = newUser("FLOW_CONFIGURATOR", null);
        login(blockedUsername, PASSWORD);
        login(blockedUsername, PASSWORD);
        JsonNode blockedUser = findUser(blockedUsername);
        // запрос идёт с тем же входом администратора, что и проверка ниже
        mockMvc.perform(patch("/api/admin/users/" + blockedUser.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());

        awaitTerminated(blockedUser);
        UserActivityEventEntity terminated = terminatedOf(blockedUser);
        // актёр и сессия — запрос администратора, объект — учётная запись, которой прервали входы
        assertThat(terminated.getUserId()).isEqualTo("admin");
        assertThat(terminated.getSessionId()).isEqualTo(sessionIdOf(adminToken).toString());
        assertThat(terminated.getEntityType()).isEqualTo("user");
        assertThat(terminated.getEntityId()).isEqualTo(blockedUser.path("id").asText());
        assertThat(terminated.getEntityTitleSnapshot()).isEqualTo(blockedUsername);
        assertThat(terminated.getResult()).isEqualTo(ActivityResult.SUCCESS);
        JsonNode details = objectMapper.readTree(terminated.getDetailsJson());
        assertThat(details.path("account").asText()).isEqualTo(blockedUsername);
        assertThat(details.path("cause").asText()).isEqualTo("user_blocked");
        assertThat(details.path("sessions_terminated").asInt()).isEqualTo(2);
        // сессия закончилась без выхода пользователя: тип «сессия истекла», а не «выход» — иначе
        // строка читается как выход самого администратора, а учётная запись видна лишь в соседней строке
        assertThat(terminated.getEventType()).isEqualTo(UserActivityType.SESSION_EXPIRED);
        assertThat(eventsOf(UserActivityType.LOGOUT)).isEmpty();
        // счётчик на событии учётной записи остаётся
        assertThat(newest("admin.user.blocked").path("sessions_terminated").asInt()).isEqualTo(2);

        // смена пароля: один вход
        String renamedUsername = newUser("FLOW_CONFIGURATOR", null);
        login(renamedUsername, PASSWORD);
        JsonNode renamedUser = findUser(renamedUsername);
        mockMvc.perform(put("/api/admin/users/" + renamedUser.path("id").asText() + "/password")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "x\"}"))
                .andExpect(status().isNoContent());

        awaitTerminated(renamedUser);
        JsonNode changed = objectMapper.readTree(terminatedOf(renamedUser).getDetailsJson());
        assertThat(changed.path("cause").asText()).isEqualTo("password_changed");
        assertThat(changed.path("sessions_terminated").asInt()).isEqualTo(1);

        // удаление учётной записи: один вход — учётной записи уже нет, событие осталось
        String deletedUsername = newUser("FLOW_CONFIGURATOR", null);
        login(deletedUsername, PASSWORD);
        JsonNode deletedUser = findUser(deletedUsername);
        mockMvc.perform(delete("/api/admin/users/" + deletedUser.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        awaitTerminated(deletedUser);
        UserActivityEventEntity deleted = terminatedOf(deletedUser);
        assertThat(deleted.getEntityTitleSnapshot()).isEqualTo(deletedUsername);
        JsonNode removed = objectMapper.readTree(deleted.getDetailsJson());
        assertThat(removed.path("cause").asText()).isEqualTo("user_deleted");
        assertThat(removed.path("sessions_terminated").asInt()).isEqualTo(1);
    }

    @Test
    void operationThatTerminatedNoSessionsLeavesNoTerminationEvent() throws Exception {
        // у пользователя нет ни одного входа: блокировать нечего
        String username = newUser("FLOW_CONFIGURATOR", null);
        JsonNode user = findUser(username);
        setEnabled(user, false, null);

        // событие учётной записи пишется в той же транзакции, что и событие завершения входов
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.blocked", 1);
        assertThat(eventsOf(UserActivityType.SESSION_EXPIRED).stream()
                .filter(event -> "auth.session.terminated".equals(event.getAction()))).isEmpty();
        assertThat(newest("admin.user.blocked").path("sessions_terminated").asInt()).isZero();
    }

    private void awaitTerminated(JsonNode user) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (terminatedOf(user) != null) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no forced session termination event for user " + user.path("id").asText());
    }

    /** Событие принудительного завершения входов учётной записи; null — его ещё нет. */
    private UserActivityEventEntity terminatedOf(JsonNode user) {
        return eventsOf(UserActivityType.SESSION_EXPIRED).stream()
                .filter(event -> "auth.session.terminated".equals(event.getAction())
                        && user.path("id").asText().equals(event.getEntityId()))
                .findFirst().orElse(null);
    }

    private UUID sessionIdOf(String token) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class, SessionTokenHasher.hash(token));
    }

    @Test
    void reasonOfBlockingAndUnblockingLivesInTheJournalNotOnTheAccount() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        JsonNode user = findUser(username);

        setEnabled(user, false, "  Ушёл из проекта, password=hunter2  ");
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.blocked", 1);
        // причина обрезана по краям и маскируется, как прочие тексты; хранится только в журнале
        JsonNode blocked = newest("admin.user.blocked");
        assertThat(blocked.path("enabled").path("new").asBoolean()).isFalse();
        assertThat(blocked.path("reason").asText()).isEqualTo("Ушёл из проекта, [REDACTED:password]");
        assertThat(blocked.path("block_status").asText()).isEqualTo("blocked");

        setEnabled(user, true, "Вернулся");
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.unblocked", 1);
        assertThat(newest("admin.user.unblocked").path("reason").asText()).isEqualTo("Вернулся");

        // причина длиннее строки журнала — обрезается, как прочие тексты
        setEnabled(user, false, "y".repeat(700));
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.blocked", 2);
        assertThat(newest("admin.user.blocked").path("reason").asText()).hasSize(500);

        // без причины ключа нет — запрос без поля ведёт себя как прежде
        setEnabled(user, true, null);
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.user.unblocked", 2);
        assertThat(newest("admin.user.unblocked").has("reason")).isFalse();

        // у учётной записи причины нет: запись о ней — только журнал
        JsonNode account = findUser(username);
        assertThat(account.path("enabled").asBoolean()).isTrue();
        assertThat(account.has("reason")).isFalse();
    }

    private void setEnabled(JsonNode user, boolean enabled, String reason) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("enabled", enabled);
        if (reason != null) {
            body.put("reason", reason);
        }
        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    /** Детали самого свежего события учётной записи с таким действием. */
    private JsonNode newest(String action) throws Exception {
        return objectMapper.readTree(eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> action.equals(event.getAction())).findFirst().orElseThrow().getDetailsJson());
    }

    // ---------- helpers ----------

    private static final String PASSWORD = "password123";

    private String adminToken() {
        return login("admin", "admin");
    }

    private String login(String username, String password) {
        try {
            MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY.formatted(username, password)))
                    .andExpect(status().isOk()).andReturn();
            return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String newUser(String globalRole, String teamRole) throws Exception {
        String username = ("ua." + UUID.randomUUID().toString().replace("-", "")).substring(0, 20);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "User " + username.substring(3, 8));
        body.put("password", PASSWORD);
        if (globalRole != null) {
            body.put("global_role", globalRole);
        } else {
            body.put("team_role", teamRole);
            body.put("team_id", DEFAULT_TEAM_ID);
        }
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private JsonNode findUser(String username) throws Exception {
        JsonNode users = data(mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()));
        for (JsonNode user : users) {
            if (username.equals(user.path("username").asText())) {
                return user;
            }
        }
        throw new IllegalStateException("user not found: " + username);
    }

    private String createConversation(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"context_key\":\"overview\"}"))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asText();
    }

    private void renameConversation(String token, String conversationId, String title) throws Exception {
        mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/rename")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", title))))
                .andExpect(status().isOk());
    }

    private String createApiKey(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(PROJECT_ID)))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("api_key").asText();
    }

    private void callWithApiKey(String plaintext) throws Exception {
        mockMvc.perform(get("/api/external/v1/ping").header("Authorization", "ApiKey " + plaintext))
                .andExpect(status().is4xxClientError());
    }

    private org.springframework.test.web.servlet.ResultActions list(String token, Map<String, String> params) throws Exception {
        var request = get("/api/user-activity").header("Authorization", "Bearer " + token);
        params.forEach(request::param);
        return mockMvc.perform(request).andExpect(status().isOk());
    }

    private JsonNode data(org.springframework.test.web.servlet.ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private JsonNode find(JsonNode items, String action) {
        for (JsonNode item : items) {
            if (action.equals(item.path("action").asText())) {
                return item;
            }
        }
        throw new AssertionError("event not found: " + action + " in " + items);
    }

    private static JsonNode findCategory(JsonNode categories, String key) {
        for (JsonNode category : categories) {
            if (key.equals(category.path("key").asText())) {
                return category;
            }
        }
        throw new AssertionError("category not found: " + key + " in " + categories);
    }

    private long maxSeq() {
        return jdbcTemplate.queryForObject("SELECT coalesce(max(seq), 0) FROM user_activity_events", Long.class);
    }

    private UserActivityEventEntity awaitNewListEvent(String action, String entityId, long afterSeq)
            throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (System.nanoTime() < end) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.USER_VIEW)) {
                if (action.equals(event.getAction()) && entityId.equals(event.getEntityId()) && event.getSeq() > afterSeq) {
                    return event;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no " + action + " event for " + entityId + " after seq " + afterSeq);
    }

    private List<UserActivityEventEntity> awaitNewEvents(String action, long afterSeq, int expected)
            throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (System.nanoTime() < end) {
            List<UserActivityEventEntity> found = new ArrayList<>();
            for (UserActivityEventEntity event : eventsOf(UserActivityType.JOURNAL_ACCESSED)) {
                if (action.equals(event.getAction()) && event.getSeq() > afterSeq) {
                    found.add(event);
                }
            }
            if (found.size() >= expected) {
                return found;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("fewer than " + expected + " " + action + " events after seq " + afterSeq);
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Ждёт событие изменения конкретной сущности: у параллельных тестов свои сущности. */
    private UserActivityEventEntity awaitEntityEvent(UUID entityId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.USER_MUTATION)) {
                if (entityId.toString().equals(event.getEntityId())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no journal event for entity " + entityId);
    }

    private void awaitEvent(UserActivityType type, String action, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).stream().filter(event -> action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getUserId() + "/"
                + event.getEntityType() + "/" + event.getEntityId()).toList());
    }
}
