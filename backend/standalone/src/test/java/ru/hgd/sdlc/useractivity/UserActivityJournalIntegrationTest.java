package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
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
 * <p>
 * События создают администратор и участники команды, а содержимое строк API возвращает только аудитору:
 * тому, кто видит один факт записи, закрыты и контекст строки, и отбор по нему. Поэтому чтение журнала
 * с проверкой содержимого или с фильтром контекста ({@code user}, {@code q}, проект, сущность) идёт
 * от имени аудитора тестового профиля ({@link #auditorToken()}). Администратор остаётся читателем там,
 * где проверяется его собственный доступ: факт записи, фильтры самого события (тип, результат, время),
 * сводка и пределы выгрузки.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivityJournalIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";

    @Autowired
    private MockMvc mockMvc;
    @SpyBean
    private AcpProcessSettings agentSettings;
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
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private AsyncTaskExecutor applicationTaskExecutor;
    /** Потоковые ответы: тело пишет нить, запущенная после выхода нити запроса из цепочки фильтров. */
    private StreamingResponses streaming;

    @BeforeEach
    void streamingResponses() {
        streaming = StreamingResponses.install(handlerAdapter, applicationTaskExecutor);
    }


    /** Граница номеров строк на начало теста: ждущие помощники считают только строки с большим номером. */
    private long seqFloor;

    @BeforeEach
    void resetJournal() throws InterruptedException {
        // вход аудитора один на контекст, и сам он пишет событие LOGIN: токен берётся до очистки таблицы,
        // чтобы в тесте, которому он понадобился первым, это событие не легло между действием и чтением
        auditorToken();
        // событие политики при старте контекста и события предыдущего теста дописываются после ответа:
        // ждём, пока очередь пуста и число строк перестало расти, иначе они ложатся в уже очищенную таблицу
        awaitIdle();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        seqFloor = maxSeq();
    }

    /**
     * Очередь пуста ещё в тот момент, когда нить записи несёт последний батч, — поэтому ждём не пустой очередь,
     * а видимый в таблице зонд: он встаёт в очередь после всего пришедшего до него и записывается последним.
     */
    private void awaitIdle() throws InterruptedException {
        UUID probe = JournalProbe.enqueue(writer);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!JournalProbe.written(activityRepository, probe) || writer.pendingCount() != 0) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not drain the journal within " + AWAIT_TIMEOUT_SECONDS + "s");
            }
            Thread.sleep(20);
        }
    }

    @Test
    void successfulAndFailedLoginsAreRecordedWithFullClientAddress() throws Exception {
        String admin = adminToken();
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

        // кто вошёл и откуда — видит только аудитор: администратору выборка по пользователю закрыта,
        // а без фильтра контекста та же строка приходит одним фактом записи
        administratorIsRefused(admin, Map.of("user", "admin"));
        JsonNode asAdmin = data(list(admin, Map.of("types", "LOGIN")));
        JsonNode fact = asAdmin.get("items").get(0);
        assertThat(asAdmin.get("masked").asBoolean()).isTrue();
        assertThat(fact.get("action").asText()).isEqualTo("auth.login");
        // факт записи — время, класс действия, результат и HTTP-статус, и никаких других ключей: ни контекста
        // (кто, откуда, details), ни служебных столбцов строки (номер, версия схемы, код ошибки) — даже с null
        List<String> factFields = new ArrayList<>();
        fact.fieldNames().forEachRemaining(factFields::add);
        assertThat(factFields).containsExactlyElementsOf(UserActivityFacts.FIELDS);
        assertThat(fact.get("status_code").asInt()).isEqualTo(200);
        assertThat(fact.has("user_id")).isFalse();
        assertThat(fact.has("ip")).isFalse();
        assertThat(fact.has("details")).isFalse();
        assertThat(fact.has("seq")).isFalse();
        assertThat(fact.has("schema_version")).isFalse();
        assertThat(fact.has("error_code")).isFalse();

        JsonNode logins = data(list(auditorToken(), Map.of("user", "admin", "types", "LOGIN")));
        // аудитору строка приходит целиком: отметки маскировки у его страницы нет
        assertThat(logins.has("masked")).isFalse();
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
        // в деталях — область события; ни пароля, ни срока в событии от перехватчика нет
        assertThat(login.get("details").path("scope").asText()).isEqualTo("authentication");
        assertThat(login.get("status_code").asInt()).isEqualTo(200);
        // способ входа и сессия — каждое в своём поле
        assertThat(login.get("auth_method").asText()).isEqualTo("session");
        assertThat(login.get("session_id").asText()).isEqualTo(login.get("entity_id").asText());

        JsonNode failed = data(list(auditorToken(), Map.of("types", "LOGIN_FAILED")));
        assertThat(failed.get("items")).hasSize(1);
        JsonNode failure = failed.get("items").get(0);
        assertThat(failure.get("result").asText()).isEqualTo("DENIED");
        assertThat(failure.get("error_code").asText()).isEqualTo("user_not_found");
        // текст ошибки журнал не хранит: неудачу называет только код
        assertThat(failure.has("error_message")).isFalse();
        // вход по паролю: способ входа известен и для неудачной попытки
        assertThat(failure.get("auth_method").asText()).isEqualTo("session");
        assertThat(failure.get("ip").asText()).isEqualTo("127.0.0.1");
        assertThat(failure.get("status_code").asInt()).isEqualTo(401);
        // настоящая причина видна журналу, а не клиенту
        assertThat(failure.get("details").path("reason").asText()).isEqualTo("user_not_found");
        assertThat(failure.get("details").path("scope").asText()).isEqualTo("authentication");
        // пароль в событии нет ни в каком виде
        assertThat(failure.toString()).doesNotContain("wrong-password");
    }

    @Test
    void logoutIsRecorded() throws Exception {
        String token = login("admin", "admin");

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        awaitEvent(UserActivityType.LOGOUT, "auth.logout", 1);
        JsonNode items = data(list(auditorToken(), Map.of("user", "admin", "types", "LOGOUT"))).get("items");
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
        JsonNode items = data(list(auditorToken(), Map.of("user", username, "types", "USER_MUTATION"))).get("items");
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
    void deniedMutationIsRecordedAsAccessDeniedWithTheCodeAndTheRequiredRole() throws Exception {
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
        JsonNode items = data(list(auditorToken(), Map.of("user", username, "types", "ACCESS_DENIED"))).get("items");
        assertThat(items).hasSize(2);
        JsonNode denied = items.get(1);
        assertThat(denied.get("result").asText()).isEqualTo("DENIED");
        assertThat(denied.get("status_code").asInt()).isEqualTo(403);
        assertThat(denied.get("details").get("resource").asText()).isEqualTo("/api/settings/runtime");
        // текст отказа журнал не хранит: отказ назван стабильным кодом и ключом required_role
        assertThat(denied.has("error_message")).isFalse();
        assertThat(denied.get("error_code").asText()).startsWith("access_denied");
        assertThat(denied.get("details").get("required_role").asText()).isNotBlank();
        assertThat(items.get(0).get("action").asText()).isEqualTo("admin.users.get");
    }

    /**
     * Изменение проекта записывается по факту запроса: кто, что и над каким объектом. Названия — было и
     * стало — журнал не читает, поэтому значения полей в строке не появляются.
     */
    @Test
    void changeOfAProjectIsRecordedWithoutTheFieldValues() throws Exception {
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
        assertThat(event.getEntityId()).isEqualTo(projectId.toString());
        assertThat(event.getProjectId()).isEqualTo(projectId);
        assertThat(event.getUserId()).isEqualTo("admin");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(200);
        JsonNode details = objectMapper.readTree(event.getDetailsJson());
        assertThat(details.has("changes")).isFalse();
        assertThat(event.getDetailsJson()).doesNotContain("Alpha").doesNotContain("Beta").doesNotContain("unchanged");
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
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(keyProject())))))
                .andExpect(status().isCreated()).andReturn();
        String plaintext = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("api_key").asText();

        awaitEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.api_keys.create", 1);
        JsonNode event = data(list(auditorToken(), Map.of("types", "ADMIN_SETTINGS_CHANGED"))).get("items").get(0);
        // событие пишет перехватчик: ответ не называет идентификатор ключа — объект события раздел настроек
        assertThat(event.get("entity_type").asText()).isEqualTo("system_settings");
        assertThat(event.get("entity_id").asText()).isEqualTo("api-keys");
        assertThat(event.toString()).doesNotContain(plaintext);
    }

    @Test
    void apiKeyUseIsRecordedOncePerCoalesceWindow() throws Exception {
        String plaintext = createApiKey("ci-window");
        awaitEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.api_keys.create", 1);

        callWithApiKey(plaintext);
        callWithApiKey(plaintext);

        awaitEvent(UserActivityType.API_KEY_USED, "api_key.authenticated", 1);
        Thread.sleep(400);
        assertThat(eventsOf(UserActivityType.API_KEY_USED)).hasSize(1);
        JsonNode event = data(list(auditorToken(), Map.of("types", "API_KEY_USED"))).get("items").get(0);
        assertThat(event.get("user_id").asText()).isEqualTo("system");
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
        assertThat(settings).hasSize(ActivityCategory.values().length);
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
        JsonNode event = data(list(auditorToken(), Map.of("types", "ADMIN_AUDIT_TOGGLED"))).get("items").get(0);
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

    // списки журнал не пишет: просмотр записан для карточки объекта, а не для списка раздела
    @Test
    void pageViewsAreOffWhileTheDeploymentKeepsThemOffAndAreRecordedAsFactsOnceEnabled() throws Exception {
        // тестовый профиль снимает политику по умолчанию (там просмотры включены): выключены они здесь только настройкой
        JsonNode pageViews = findCategory(data(mockMvc.perform(get("/api/settings/user-activity")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())), "user_view");
        assertThat(pageViews.get("capture_available").asBoolean()).isTrue();
        assertThat(pageViews.get("enabled").asBoolean()).isFalse();

        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Viewed")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        mockMvc.perform(patch("/api/settings/user-activity/user-view")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/projects").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/projects/" + projectId).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.USER_VIEW, "projects.get", 1);
        UserActivityEventEntity view = eventsOf(UserActivityType.USER_VIEW).get(0);
        JsonNode details = objectMapper.readTree(view.getDetailsJson());
        assertThat(view.getUserId()).isEqualTo("admin");
        assertThat(view.getEntityType()).isEqualTo("project");
        assertThat(view.getEntityId()).isEqualTo(projectId.toString());
        assertThat(details.get("view_kind").asText()).isEqualTo("resource");
        assertThat(details.has("section")).isFalse();
        // факт без содержимого: вид и, если ответ называет списки, число записей и их идентификаторы — ни названий, ни описаний
        assertThat(details.fieldNames()).toIterable().isSubsetOf("view_kind", "records_number", "shown_ids",
                "shown_ids_truncated", "shown_lists", "query");
        assertThat(view.getDetailsJson()).doesNotContain("Viewed");
        // карточка прочитана после списка: её строка записана последней из прочитанного — список строки не оставил
        awaitIdle();
        assertThat(eventsOf(UserActivityType.USER_VIEW)).filteredOn(event -> event.getSeq() > seqFloor).hasSize(1);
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

    // карточка записи читается по номеру строки: аудитору — целиком, администратору — факт; чтение карточки и
    // выбор субъекта — свои события доступа к журналу, субъекты открыты только аудитору
    @Test
    void cardIsReadByItsRowNumberAndLeavesOneAccessEventWhileActorsAreTheAuditors() throws Exception {
        String admin = adminToken();
        String username = newUser("FLOW_CONFIGURATOR", null);
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.create", 1);
        String auditor = auditorToken();
        JsonNode created = find(data(list(auditor, Map.of("user", "admin", "types", "ADMIN_USER_CHANGED"))).path("items"),
                "admin.users.create");
        long seq = created.path("seq").asLong();
        long before = maxSeq();

        JsonNode asAuditor = data(mockMvc.perform(get("/api/user-activity/" + seq)
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(asAuditor.path("user_id").asText()).isEqualTo("admin");
        assertThat(asAuditor.path("seq").asLong()).isEqualTo(seq);
        // сведения события — только факты тела (идентификаторы, закрытые словари): у создания с глобальной
        // ролью их нет; введённого отображаемого имени и пароля в карточке нет
        assertThat(asAuditor.toString()).doesNotContain("User " + username.substring(3, 8)).doesNotContain(PASSWORD);
        assertThat(asAuditor.has("masked")).isFalse();
        // администратору — та же строка факта, что в его списке: ровно поля факта, без номера и контекста
        JsonNode asAdmin = data(mockMvc.perform(get("/api/user-activity/" + seq)
                .header("Authorization", "Bearer " + admin)).andExpect(status().isOk()));
        List<String> adminFields = new ArrayList<>();
        asAdmin.fieldNames().forEachRemaining(adminFields::add);
        // событие пишет перехватчик — у факта есть и код ответа
        assertThat(adminFields).containsExactlyElementsOf(UserActivityFacts.FIELDS);
        assertThat(asAdmin.path("status_code").asInt()).isEqualTo(201);
        assertThat(asAdmin.path("action").asText()).isEqualTo("admin.users.create");
        // записи нет или в адресе не номер — одно «не найдено»
        for (String unknown : List.of("987654321", "not-a-number")) {
            JsonNode error = objectMapper.readTree(mockMvc.perform(get("/api/user-activity/" + unknown)
                            .header("Authorization", "Bearer " + admin)).andExpect(status().isNotFound())
                    .andReturn().getResponse().getContentAsString()).path("error");
            assertThat(error.path("code").asText()).isEqualTo("not_found");
        }

        // каждое чтение карточки — одно событие доступа к журналу, названное номером строки, без её содержимого
        awaitIdle();
        List<UserActivityEventEntity> cards = new ArrayList<>();
        for (UserActivityEventEntity event : eventsOf(UserActivityType.JOURNAL_ACCESSED)) {
            if ("user_activity.card".equals(event.getAction()) && event.getSeq() > before) {
                cards.add(event);
            }
        }
        assertThat(cards).hasSize(4);
        assertThat(cards.stream().filter(event -> JournalAuditor.USERNAME.equals(event.getUserId()))).hasSize(1);
        assertThat(cards.stream().filter(event -> "admin".equals(event.getUserId()))).hasSize(3);
        assertThat(cards.stream().filter(event -> event.getResult() == ActivityResult.SUCCESS)).hasSize(2);
        // адрес без существующей строки — тоже чтение карточки: неудача с кодом ответа 404
        assertThat(cards.stream().filter(event -> event.getResult() == ActivityResult.FAILURE))
                .hasSize(2).allSatisfy(event -> assertThat(event.getStatusCode()).isEqualTo(404));
        // событие называет только номер строки: объект — сам журнал, содержимого записи в нём нет
        assertThat(cards).allSatisfy(event -> {
            assertThat(event.getEntityType()).isEqualTo("user_activity");
            // у неудачного чтения сведений нет: с JSONB пустые сведения читаются как null
            assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("admin.users.create");
        });
        UserActivityEventEntity opened = cards.stream()
                .filter(event -> JournalAuditor.USERNAME.equals(event.getUserId())).findFirst().orElseThrow();
        assertThat(objectMapper.readTree(opened.getDetailsJson()).path("event_seq").asLong()).isEqualTo(seq);
        assertThat(eventsOf(UserActivityType.USER_VIEW)).filteredOn(event -> event.getSeq() > before).isEmpty();

        // субъекты для фильтра: только аудитору, из записанных событий, без текста поиска в событии
        long actorsBefore = maxSeq();
        JsonNode actors = data(mockMvc.perform(get("/api/user-activity/actors").param("q", "dmi")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(actors.toString()).contains("\"user_id\":\"admin\"");
        assertThat(actors.findValuesAsText("user_id")).doesNotHaveDuplicates();
        assertThat(data(mockMvc.perform(get("/api/user-activity/actors").param("limit", "500")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk())).size()).isLessThanOrEqualTo(50);
        mockMvc.perform(get("/api/user-activity/actors").param("q", "dmi")
                .header("Authorization", "Bearer " + admin)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/actors").param("q", "a".repeat(201))
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isBadRequest());
        // три обращения аудитора: поиск «dmi», весь список и слишком длинный поиск (отказ 400)
        List<UserActivityEventEntity> lookups = awaitNewEvents("user_activity.actors", actorsBefore, 3);
        awaitIdle();
        UserActivityEventEntity searched = lookups.stream().filter(event -> {
            try {
                return objectMapper.readTree(String.valueOf(event.getDetailsJson())).path("q_length").asInt() == 3;
            } catch (java.io.IOException unreadable) {
                return false;
            }
        }).findFirst().orElseThrow();
        JsonNode lookupDetails = objectMapper.readTree(searched.getDetailsJson());
        assertThat(lookupDetails.path("q_length").asInt()).isEqualTo(3);
        assertThat(lookupDetails.has("q")).isFalse();
        assertThat(lookupDetails.path("records_number").asInt()).isPositive();
    }

    // список — не просмотр: строк он не оставляет; карточка объекта записывается и называется идентификатором, без содержимого
    @Test
    void listOfProjectsLeavesNoViewWhileTheProjectCardIsJournaledWithoutItsContent() throws Exception {
        String admin = adminToken();
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Viewed")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        long before = maxSeq();
        mockMvc.perform(patch("/api/settings/user-activity/user-view")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(get("/api/projects")
                .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn();
        JsonNode listed = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertThat(listed.size()).isPositive();
        String firstProjectName = listed.get(0).path("name").asText();
        // карточка прочитана после списка и записывается после всего прочитанного раньше
        mockMvc.perform(get("/api/projects/" + projectId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        UserActivityEventEntity view = awaitNewListEvent("projects.get", projectId.toString(), before);
        JsonNode details = objectMapper.readTree(view.getDetailsJson());
        assertThat(details.path("view_kind").asText()).isEqualTo("resource");
        // содержимое показанных записей — названия, описания — в событие не попадает
        assertThat(view.getDetailsJson()).doesNotContain(firstProjectName).doesNotContain("Viewed");
        awaitIdle();
        assertThat(eventsOf(UserActivityType.USER_VIEW)).filteredOn(event -> event.getSeq() > before).hasSize(1);
    }

    // чтение журнала называет номера показанных строк; дозагрузка (больше строк) видна отдельным событием
    @Test
    void readingTheJournalNamesTheShownRowsAndLoadingMoreIsAnotherEvent() throws Exception {
        // номера показанных строк — контекст: читает аудитор
        String admin = auditorToken();
        // в журнале хватает строк для второй страницы: два обращения к журналу уже оставили в нём строки
        long warmUp = maxSeq();
        mockMvc.perform(get("/api/user-activity").param("limit", "1").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        // запись журнала асинхронная: события разогрева должны лечь в базу раньше, чем отмечена граница,
        // иначе опоздавшее событие разогрева попадает в число новых
        awaitNewEvents("user_activity.list", warmUp, 1);
        awaitNewEvents("user_activity.summary", warmUp, 1);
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

    /**
     * Право читать журнал проверяется до разбора фильтров: пользователь без права получает 403 и с неверным
     * фильтром, а события о чтении или выгрузке журнала не оставляет — иначе любой API-ключ заливал бы
     * журнал строками о неудачных чтениях.
     */
    @Test
    void viewerIsCheckedBeforeTheFiltersAreParsed() throws Exception {
        String username = newUser(null, "DEV");
        String token = login(username, PASSWORD);

        mockMvc.perform(get("/api/user-activity").param("from", "garbage").param("categories", "banana")
                .header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/export").param("from", "garbage")
                .header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());

        // отказ записан перехватчиком событием доступа (повторы с одного адреса сливаются); событий чтения и выгрузки нет.
        // События дописываются нитью писателя после ответа: отсутствие и наличие проверяются за барьером записи
        awaitIdle();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE user_id = ?"
                + " AND event_type IN ('JOURNAL_ACCESSED', 'EXPORT')", Long.class, username)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE user_id = ?"
                + " AND event_type = 'ACCESS_DENIED'", Long.class, username)).isPositive();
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

        export(auditorToken);
    }

    @Test
    void regularUserIsNotAllowedToTheJournal() throws Exception {
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY.formatted("admin", "admin"))).andExpect(status().isOk());
        String token = login(newUser(null, "DEV"), PASSWORD);

        // обычный пользователь не видит ничего связанного с журналом: ни списка, ни сводки, ни выгрузки
        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity").param("user", "admin").param("types", "LOGIN,ADMIN_SETTINGS_CHANGED")
                .header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        // при этом его собственный вход по-прежнему попадает в журнал: факт записи видит администратор, кто входил — аудитор
        awaitEvent(UserActivityType.LOGIN, "auth.login", 2);
    }

    @Test
    void exportWritesCsvAndRecordsExportEvent() throws Exception {
        String admin = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);

        // содержимое строк файла открыто аудитору: выгружает он, отметки маскировки в ответе нет
        MvcResult result = export("LOGIN", auditorToken());
        assertThat(result.getResponse().getHeader("X-Export-Masked")).isNull();
        assertThat(result.getResponse().getContentType()).startsWith("text/csv");
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"user-activity.csv\"");
        // выгрузка потоковая: числа строк и признака обрезки в заголовках нет — они известны после последней строки
        assertThat(result.getResponse().getHeader("X-Export-Rows")).isNull();
        assertThat(result.getResponse().getHeader("X-Export-Truncated")).isNull();
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFoccurred_at;seq;user_id;username_snapshot;event_type");
        assertThat(csv).contains("LOGIN;auth;auth.login");
        assertThat(csv).doesNotContain("password");

        // выгрузка записывается через очередь — событие появляется не сразу после ответа
        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 1);
        JsonNode export = data(list(auditorToken(), Map.of("types", "EXPORT"))).get("items").get(0);
        assertThat(export.get("action").asText()).isEqualTo("user_activity.export.csv");
        assertThat(export.get("details").get("rows").asInt()).isEqualTo(1);
        assertThat(export.get("details").get("format").asText()).isEqualTo("csv");
        assertThat(export.get("details").get("truncated").asBoolean()).isFalse();

        // та же выгрузка администратору — то же число строк, но без контекста и данных: об этом говорит заголовок
        MvcResult masked = export("LOGIN", admin);
        assertThat(masked.getResponse().getHeader("X-Export-Masked")).isEqualTo("true");
        String maskedCsv = masked.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(maskedCsv.split("\r\n")).hasSize(2);
        assertThat(maskedCsv).doesNotContain("admin;Admin;");
    }

    // выгрузка обрезана по пределу строк: об этом говорит заголовок ответа, а в файле ровно предел строк
    @Test
    void exportOverTheLimitReportsItsTruncationInHeaders() throws Exception {
        String adminToken = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
        List<UUID> rows = new java.util.ArrayList<>();
        for (int i = 0; i <= UserActivityQueryService.EXPORT_LIMIT; i++) {
            rows.add(UUID.randomUUID());
        }
        jdbcTemplate.batchUpdate("""
                        INSERT INTO audit.user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)
                        VALUES (?, now(), 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS', 1)
                        """, rows, 1_000, (statement, id) -> statement.setObject(1, id));

        MvcResult result = export("LOGIN", adminToken);

        assertThat(result.getResponse().getHeader("X-Export-Truncated")).isEqualTo("true");
        // строк в файле ровно предел, плюс строка заголовка CSV
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.split("\r\n")).filteredOn(line -> !line.isBlank()).hasSize(UserActivityQueryService.EXPORT_LIMIT + 1);
    }

    // выгрузка в пределах предела строк не обрезана: ровно на пределе и на строку меньше — признак превышения
    // спрашивает у базы наличие строки за пределом, а не число строк выборки
    @ParameterizedTest
    @ValueSource(ints = {UserActivityQueryService.EXPORT_LIMIT - 1, UserActivityQueryService.EXPORT_LIMIT})
    void exportAtOrBelowTheLimitIsNotTruncated(int rowsInTheJournal) throws Exception {
        String adminToken = adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
        List<UUID> rows = new java.util.ArrayList<>();
        // событие входа администратора уже в журнале: добираем выборку до нужного числа строк
        for (int i = 1; i < rowsInTheJournal; i++) {
            rows.add(UUID.randomUUID());
        }
        jdbcTemplate.batchUpdate("""
                        INSERT INTO audit.user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)
                        VALUES (?, now(), 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS', 1)
                        """, rows, 1_000, (statement, id) -> statement.setObject(1, id));

        MvcResult result = export("LOGIN", adminToken);

        assertThat(result.getResponse().getHeader("X-Export-Truncated")).isNotEqualTo("true");
        String csv = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.split("\r\n")).filteredOn(line -> !line.isBlank()).hasSize(rowsInTheJournal + 1);
    }

    /** Потоковая выгрузка: тело собирается, пока пишется поток ответа — ждём его окончания. */
    private MvcResult export(String types, String token) throws Exception {
        return export(token, "types", types);
    }

    private MvcResult export(String token, String... params) throws Exception {
        var request = get("/api/user-activity/export").header("Authorization", "Bearer " + token);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        MvcResult opened = streaming.open(mockMvc, request);
        streaming.write(mockMvc, opened);
        return opened;
    }

    @Test
    void cursorPaginationWalksNewestFirstWithoutDuplicates() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);
        renameConversation(token, createConversation(token), "first");
        renameConversation(token, createConversation(token), "second");
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.rename", 2);

        // выборка задана пользователем и поиском — эти фильтры контекста открыты только аудитору
        String auditor = auditorToken();
        JsonNode first = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("limit", "1")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(first.get("items")).hasSize(1);
        assertThat(first.get("next_cursor").isTextual()).isTrue();
        JsonNode second = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("limit", "1")
                .param("cursor", first.get("next_cursor").asText())
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.has("next_cursor")).isFalse();
        assertThat(second.get("items").get(0).get("seq").asLong())
                .isLessThan(first.get("items").get(0).get("seq").asLong());
        assertThat(second.get("items").get(0).get("entity_id").asText())
                .isNotEqualTo(first.get("items").get(0).get("entity_id").asText());

        // администратору та же выборка закрыта, а окно чтения и разбор фильтров — по-прежнему на нём
        administratorIsRefused(adminToken(), Map.of("user", username, "q", "conversations.rename"));
        mockMvc.perform(get("/api/user-activity").param("cursor", "garbage")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user-activity").param("types", "NOT_A_TYPE")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user-activity")).andExpect(status().isUnauthorized());
    }

    // постраничное листание — как в списке запусков: окно строк по номеру, общее число выборки,
    // а чтение каждой страницы после первой — отдельное событие с фактом страницы
    @Test
    void pagesByNumberNameTheirWindowAndTheSizeOfTheSelection() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);
        for (int i = 1; i <= 3; i++) {
            renameConversation(token, createConversation(token), "name-" + i);
        }
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.rename", 3);
        long before = maxSeq();
        // выборка задана пользователем и поиском — фильтрами контекста, открытыми только аудитору;
        // события о чтении каждой страницы он оставляет те же, что и администратор
        String auditor = auditorToken();

        JsonNode first = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("page", "0").param("size", "2")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(first.get("items")).hasSize(2);
        assertThat(first.get("total").asLong()).isEqualTo(3);
        assertThat(first.get("page").asInt()).isZero();
        assertThat(first.get("size").asInt()).isEqualTo(2);
        assertThat(first.get("next_cursor").isTextual()).isTrue();

        JsonNode second = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("page", "1").param("size", "2")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.get("total").asLong()).isEqualTo(3);
        assertThat(second.has("next_cursor")).isFalse();
        assertThat(second.get("items").get(0).get("seq").asLong())
                .isLessThan(first.get("items").get(1).get("seq").asLong());

        // за последней страницей строк нет, а число выборки то же: страница понимает, что дальше пусто
        JsonNode beyond = data(mockMvc.perform(get("/api/user-activity")
                .param("user", username).param("q", "conversations.rename").param("page", "7").param("size", "2")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        assertThat(beyond.get("items")).isEmpty();
        assertThat(beyond.get("total").asLong()).isEqualTo(3);

        List<UserActivityEventEntity> reads = awaitNewEvents("user_activity.list", before, 3);
        assertThat(reads).hasSize(3);
        assertThat(reads.stream().filter(read -> nextPage(read)).count()).isEqualTo(2);
        assertThat(reads.stream().filter(read -> !nextPage(read)).count()).isEqualTo(1);
    }

    private boolean nextPage(UserActivityEventEntity read) {
        try {
            return objectMapper.readTree(read.getDetailsJson()).path("next_page").asBoolean();
        } catch (JsonProcessingException unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    @Test
    void listFiltersByTimeWindowTextSearchAndEntity() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        String token = login(username, PASSWORD);
        renameConversation(token, createConversation(token), "renamed");
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.rename", 1);
        JsonNode event = data(list(auditorToken(), Map.of("user", username, "types", "USER_MUTATION"))).get("items").get(0);

        // окно времени говорит о самом событии, а не о том, кто и над чем действовал: фильтр открыт и администратору
        String from = Instant.now().minusSeconds(60).toString();
        String to = Instant.now().plusSeconds(60).toString();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("from", from).param("to", to)
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items").size())
                .isGreaterThan(0);
        assertThat(data(mockMvc.perform(get("/api/user-activity")
                .param("from", Instant.now().plusSeconds(3600).toString())
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk())).get("items")).isEmpty();
        // поиск и отбор по сущности отвечают на вопрос «над чем»: они открыты только аудитору
        String auditor = auditorToken();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("q", "assistant.conversations.rename")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk())).get("items")).isNotEmpty();
        assertThat(data(mockMvc.perform(get("/api/user-activity").param("q", "no-such-thing-xyz")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk())).get("items")).isEmpty();
        JsonNode byEntity = data(mockMvc.perform(get("/api/user-activity")
                .param("entity_type", "conversation").param("entity_id", event.get("entity_id").asText())
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk()));
        // история одной сущности: и создание (идентификатор взят из ответа), и переименование
        assertThat(byEntity.get("items")).hasSize(2);
        assertThat(byEntity.get("items").findValuesAsText("action"))
                .containsExactlyInAnyOrder("assistant.conversations.create", "assistant.conversations.rename");
        administratorIsRefused(adminToken(), Map.of("q", "assistant.conversations.rename"));
        administratorIsRefused(adminToken(),
                Map.of("entity_type", "conversation", "entity_id", event.get("entity_id").asText()));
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
        // Имитируем ошибку запуска независимо от установленных на машине агентов.
        doReturn("exit 1").when(agentSettings).getRuntimeAgentLaunchCommand(anyString());
        String token = login("admin", "admin");
        String conversationId = createConversation(token);
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.create", 1);

        MvcResult opened = mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/chat/stream")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        opened.getAsyncResult(30_000L);
        mockMvc.perform(asyncDispatch(opened))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("error"));
        verify(agentSettings).getRuntimeAgentLaunchCommand(anyString());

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

        // счёт по типу и действию закрывается строкой отказа прочих тестов того же класса: строка ждётся
        // по признаку именно этого отказа — отклонённой настройки ассистента
        UserActivityEventEntity rejected = awaitAssistantSettingRejection();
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
        export("LOGIN", token);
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
        // вход администратора — строка, которую выгружают
        adminToken();
        awaitEvent(UserActivityType.LOGIN, "auth.login", 1);
        Instant from = Instant.parse("2020-01-01T00:00:00Z");
        // выгрузка отобрана пользователем и поиском: такие фильтры открыты только аудитору — выгружает он
        String auditor = auditorToken();

        mockMvc.perform(get("/api/user-activity/export").param("types", "LOGIN").param("q", "secret-value-123")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk());
        MvcResult exported = export(auditor, "types", "LOGIN", "user", "admin", "from", from.toString());
        String csv = exported.getResponse().getContentAsString(StandardCharsets.UTF_8);
        byte[] csvBytes = exported.getResponse().getContentAsByteArray();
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
        // размер и SHA-256 файла: по ним файл позже связывают с этим событием
        assertThat(details.get("bytes").asInt()).isEqualTo(csvBytes.length);
        assertThat(details.get("sha256").asText()).hasSize(64).isEqualTo(sha256(csvBytes));
        // вынесенные строки названы диапазоном номеров цепочки: строка одна — она же первая и последняя
        long loginSeq = jdbcTemplate.queryForObject(
                "SELECT seq FROM audit.user_activity_events WHERE event_type = 'LOGIN'", Long.class);
        assertThat(details.get("first_seq").asLong()).isEqualTo(loginSeq);
        assertThat(details.get("last_seq").asLong()).isEqualTo(loginSeq);
        assertThat(csv).contains(";" + loginSeq + ";admin;");

        // поисковую строку журнал не хранит — только её длину
        UserActivityEventEntity searched = eventsOf(UserActivityType.EXPORT).get(1);
        JsonNode searchedDetails = objectMapper.readTree(searched.getDetailsJson());
        assertThat(searchedDetails.get("rows").asInt()).isZero();
        assertThat(searchedDetails.get("filters").path("q_length").asInt()).isEqualTo(16);
        assertThat(searched.getDetailsJson()).doesNotContain("secret-value-123");
        assertThat(eventsOf(UserActivityType.EXPORT)).hasSize(2);

        // идентификатор запроса входа — контекст строки: его тоже возвращает только аудитор
        JsonNode login = data(mockMvc.perform(get("/api/user-activity").param("types", "LOGIN")
                .header("Authorization", "Bearer " + auditor)).andExpect(status().isOk())).get("items").get(0);
        assertThat(login.get("request_id").asText()).isNotBlank();
        assertThat(login.get("request_id").asText()).hasSize(36);
    }

    // выгрузка, отклонённая фильтром, — тоже событие: кто, с какими фильтрами и с какой ошибкой; файла нет
    @Test
    void rejectedExportIsRecordedWithTheCodeAndWithoutAnyFile() throws Exception {
        // фильтры выгрузки включают поиск, а он открыт только аудитору: администратору тот же запрос
        // отвечал бы отказом в доступе (403) раньше, чем разбирается фильтр, — ошибки фильтра не будет
        mockMvc.perform(get("/api/user-activity/export").param("types", "NO_SUCH_TYPE").param("q", "secret-value-123")
                .header("Authorization", "Bearer " + auditorToken())).andExpect(status().isBadRequest());

        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 1);
        UserActivityEventEntity rejected = eventsOf(UserActivityType.EXPORT).get(0);
        assertThat(rejected.getUserId()).isEqualTo(JournalAuditor.USERNAME);
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rejected.getErrorCode()).isEqualTo("validation_error");
        assertThat(rejected.getErrorMessage()).isNull();
        JsonNode details = objectMapper.readTree(rejected.getDetailsJson());
        assertThat(details.path("rows").asInt()).isZero();
        assertThat(details.path("filters").path("types").asText()).isEqualTo("NO_SUCH_TYPE");
        assertThat(details.path("filters").path("q_length").asInt()).isEqualTo(16);
        // файла не было — нет ни размера, ни суммы, ни номеров строк
        assertThat(details.has("bytes")).isFalse();
        assertThat(details.has("sha256")).isFalse();
        assertThat(details.has("first_seq")).isFalse();
        assertThat(rejected.getDetailsJson()).doesNotContain("secret-value-123");
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    @Test
    void readingTheSummaryIsJournaledAndTheSearchStringStaysOutOfTheJournal() throws Exception {
        // сводка открыта администратору; поиск по журналу — фильтр контекста, его читает только аудитор
        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + adminToken())).andExpect(status().isOk()));
        // потери и дописанные повтором разведены: карточка не смешивает их
        assertThat(summary.get("failed_writes").asInt()).isZero();
        assertThat(summary.get("lost_writes").asInt()).isZero();
        mockMvc.perform(get("/api/user-activity").param("q", "secret-value-123")
                .header("Authorization", "Bearer " + auditorToken())).andExpect(status().isOk());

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
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(keyProject())))))
                .andExpect(status().isBadRequest());

        awaitEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.api_keys.create", 1);
        UserActivityEventEntity rejected = eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED).get(0);
        assertThat(rejected.getUserId()).isEqualTo("admin");
        // строку отказа пишет перехватчик — как любую неудачу изменения настроек
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rejected.getEntityTitleSnapshot()).isEqualTo("api-keys");
        assertThat(rejected.getErrorMessage()).isNull();
        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED)).hasSize(1);
    }

    private UUID sessionIdOf(String token) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class, SessionTokenHasher.hash(token));
    }

    // причина блокировки — свободный текст: изменение учётной записи записывает перехватчик, сведениями
    // события — только факты тела (идентификаторы, закрытые словари), и причина в журнал не попадает;
    // на учётной записи её тоже нет
    @Test
    void reasonOfBlockingAndUnblockingIsStoredNeitherInTheJournalNorOnTheAccount() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        JsonNode user = findUser(username);

        setEnabled(user, false, "  Ушёл из проекта, password=hunter2  ");
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.update", 1);
        // событие называет учётную запись и действие изменения — без введённого текста
        UserActivityEventEntity blocked = newest("admin.users.update");
        assertThat(blocked.getEntityId()).isEqualTo(user.path("id").asText());
        assertThat(blocked.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(String.valueOf(blocked.getDetailsJson())).doesNotContain("reason").doesNotContain("Ушёл");

        setEnabled(user, true, "Вернулся");
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.update", 2);
        assertThat(String.valueOf(newest("admin.users.update").getDetailsJson())).doesNotContain("reason");

        // длинная причина не мешает запросу — и тоже не сохраняется
        setEnabled(user, false, "y".repeat(700));
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.update", 3);
        assertThat(String.valueOf(newest("admin.users.update").getDetailsJson())).doesNotContain("reason");

        // без причины — то же событие
        setEnabled(user, true, null);
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.update", 4);
        assertThat(String.valueOf(newest("admin.users.update").getDetailsJson())).doesNotContain("reason");
        assertThat(eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> "admin.users.update".equals(event.getAction()))).hasSize(4)
                .allSatisfy(event -> assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS));
        // ни одна из строк журнала не несёт ни одного из введённых текстов
        assertThat(eventsOf(UserActivityType.ADMIN_USER_CHANGED).toString())
                .doesNotContain("Ушёл из проекта").doesNotContain("hunter2").doesNotContain("Вернулся")
                .doesNotContain("yyyyyy");

        // у учётной записи причины нет
        JsonNode account = findUser(username);
        assertThat(account.path("enabled").asBoolean()).isTrue();
        assertThat(account.has("reason")).isFalse();
    }

    private void setEnabled(JsonNode user, boolean enabled, String reason) throws Exception {
        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body(enabled, reason))))
                .andExpect(status().isOk());
    }

    private static Map<String, Object> body(boolean enabled, String reason) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("enabled", enabled);
        if (reason != null) {
            body.put("reason", reason);
        }
        return body;
    }

    private String adminTokenSession(String adminToken) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class,
                SessionTokenHasher.hash(adminToken)).toString();
    }

    // причина блокировки необязательна: запрос без причины выполняется, событие изменения пишется без причины
    @Test
    void blockWithoutAReasonIsPerformedAndJournaledWithoutAReason() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        JsonNode user = findUser(username);

        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        assertThat(findUser(username).path("enabled").asBoolean()).isFalse();

        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.update", 1);
        UserActivityEventEntity blocked = newest("admin.users.update");
        assertThat(blocked.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(String.valueOf(blocked.getDetailsJson())).doesNotContain("reason");
    }

    // причина из тела неудачного редактирования — свободный текст: неудачный запрос перехватчик записывает,
    // как всякий другой, — одной строкой-неудачей с кодом ответа; ни она, ни какая-либо другая строка
    // журнала причину не несёт
    @Test
    void reasonOfAFailedAccountEditStaysOutOfTheRequestEvent() throws Exception {
        String username = newUser("FLOW_CONFIGURATOR", null);
        JsonNode user = findUser(username);

        mockMvc.perform(patch("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"reason\":\"left the project\",\"display_name\":\"   \"}"))
                .andExpect(status().isBadRequest());

        UserActivityEventEntity failure = awaitEntityFailure(user.path("id").asText());
        // неудачное редактирование — одна строка того же действия, что удачное изменение
        assertThat(failure.getAction()).isEqualTo("admin.users.update");
        assertThat(failure.getStatusCode()).isEqualTo(400);
        assertThat(failure.getErrorMessage()).isNull();
        assertThat(String.valueOf(failure.getDetailsJson())).doesNotContain("left the project");
        List<UserActivityEventEntity> updates = eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> "admin.users.update".equals(event.getAction())).toList();
        assertThat(updates).hasSize(1);
        // блокировки не было — нет и удачного события изменения
        assertThat(updates).filteredOn(event -> event.getResult() == ActivityResult.SUCCESS).isEmpty();
        // ни одна из строк журнала не несёт введённый текст
        assertThat(eventsOf(UserActivityType.ADMIN_USER_CHANGED).toString()).doesNotContain("left the project");
        assertThat(findUser(username).path("enabled").asBoolean()).isTrue();
    }

    /** Ждёт неудачное событие об учётной записи, записанное после создания. */
    private UserActivityEventEntity awaitEntityFailure(String entityId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.ADMIN_USER_CHANGED)) {
                if (entityId.equals(event.getEntityId()) && event.getResult() == ActivityResult.FAILURE) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no failed ADMIN_USER_CHANGED event for " + entityId);
        return null;
    }

    /** Самое свежее событие учётной записи с таким действием (сведения удачного изменения могут быть пусты). */
    private UserActivityEventEntity newest(String action) throws Exception {
        return eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> action.equals(event.getAction())).findFirst().orElseThrow();
    }

    // ---------- helpers ----------

    private static final String PASSWORD = "password123";

    private String adminToken() {
        return login("admin", "admin");
    }

    /** Токен аудитора тестового профиля: от его имени проверяются содержимое строк и фильтры контекста. */
    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> login(JournalAuditor.USERNAME, JournalAuditor.PASSWORD));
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

    private String keyProject() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(id).name("API key " + id)
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        return id.toString();
    }

    private String createApiKey(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(keyProject())))))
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

    /**
     * Администратору закрыты фильтры контекста — отбор по пользователю, проекту, сущности и поиск: журнал
     * отвечает ему 403 с кодом {@code forbidden}. Содержимое таких выборок проверяет аудитор.
     *
     * @param admin токен читающего администратора: вход не выполняется, событие не создаётся
     */
    private void administratorIsRefused(String admin, Map<String, String> contextFilters) throws Exception {
        var request = get("/api/user-activity");
        contextFilters.forEach(request::param);
        JsonNode refused = objectMapper.readTree(mockMvc.perform(request
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString());
        assertThat(refused.path("error").path("code").asText()).isEqualTo("forbidden");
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
        return jdbcTemplate.queryForObject("SELECT coalesce(max(seq), 0) FROM audit.user_activity_events", Long.class);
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
                if (action.equals(event.getAction()) && event.getSeq() > afterSeq && event.getSeq() > seqFloor) {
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

    /** Ждёт отклонённое изменение настройки категории ассистента: у прочих тестов класса — свои строки отказа. */
    private UserActivityEventEntity awaitAssistantSettingRejection() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.ADMIN_AUDIT_TOGGLED)) {
                if (event.getSeq() > seqFloor && isRejectedAssistantSetting(event)) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no rejected assistant setting event within " + AWAIT_TIMEOUT_SECONDS + "s");
    }

    private boolean isRejectedAssistantSetting(UserActivityEventEntity event) {
        try {
            return "audit.category.rejected".equals(event.getAction())
                    && "assistant".equals(objectMapper.readTree(event.getDetailsJson()).path("category").asText());
        } catch (JsonProcessingException unreadable) {
            return false;
        }
    }

    /** Ждёт событие изменения конкретной сущности: у параллельных тестов свои сущности. */
    private UserActivityEventEntity awaitEntityEvent(UUID entityId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.USER_MUTATION)) {
                if (event.getSeq() > seqFloor && entityId.toString().equals(event.getEntityId())) {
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
            // строка прежнего теста не может удовлетворить ожидание: считаются только строки после границы
            if (eventsOf(type).stream()
                    .filter(event -> event.getSeq() > seqFloor && action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getUserId() + "/"
                + event.getEntityType() + "/" + event.getEntityId()).toList());
    }
}
