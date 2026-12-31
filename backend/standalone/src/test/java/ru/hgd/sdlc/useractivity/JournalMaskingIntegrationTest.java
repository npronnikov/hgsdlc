package ru.hgd.sdlc.useractivity;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Маскировка на настоящем конвейере запроса: то, что попадает в строку журнала из пути, из имени
 * ключа и из комментария к действию, проверяется по записанной строке, а не по санитайзеру.
 * Содержимое тела (описания, конфигурация серверов, значения настроек) журнал не читает.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalMaskingIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String PASSWORD = "password123";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private ProjectRepository projectRepository;

    @BeforeEach
    void resetJournal() {
        // Записи из finally предыдущего теста могут ещё находиться в пакете писателя.
        UUID probe = JournalProbe.enqueue(writer);
        await().atMost(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS).until(() -> JournalProbe.written(activityRepository, probe));
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void agentAndPathAreMaskedBeforeTheyAreCutInTheStoredRow() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ2aWN0aW0ifQ.SIGNATURECANARY";

        // секрет начинается до границы колонки и заканчивается после неё: в агенте клиента и в пути
        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken)
                        .header("User-Agent", "Mozilla/5.0 " + "y".repeat(470) + " " + jwt)
                        .content("{\"description\":\"agent\",\"resource_version\":0}"))
                .andExpect(status().isOk());
        mockMvc.perform(json(patch("/api/settings/scm-providers/" + "a".repeat(458) + jwt), adminToken).content("{\"name\":\"x\"}"))
                .andExpect(status().is4xxClientError());

        UserActivityEventEntity byAgent = awaitEntityEvent(UserActivityType.USER_MUTATION, projectId, 1);
        assertThat(byAgent.getUserAgent()).contains("[REDACTED:jwt]").doesNotContain("eyJhbGciOiJIUzI1");
        UserActivityEventEntity byPath = awaitAction("settings.scm_providers.update");
        assertThat(byPath.getHttpPath()).contains("[REDACTED:jwt]").doesNotContain("eyJhbGciOiJIUzI1");
        assertThat(byPath.getEntityId()).doesNotContain("eyJhbGciOiJIUzI1");
    }

    @Test
    void identifierTakenFromThePathIsMaskedBeforeItIsCut() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();

        // токен в path-переменной: путь маскируется, идентификатор сущности из той же переменной — тоже
        String githubToken = "ghp_" + "a".repeat(36);
        mockMvc.perform(json(patch("/api/projects/" + githubToken + "-opaque-tail"), adminToken)
                .content("{\"description\":\"x\"}")).andExpect(status().isBadRequest());
        mockMvc.perform(json(patch("/api/settings/scm-providers/eyJ" + "b".repeat(150) + ".eyJsubIn0.signature"), adminToken)
                .content("{\"name\":\"x\"}")).andExpect(status().isBadRequest());

        awaitCount(UserActivityType.USER_MUTATION, 1);
        awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);
        UserActivityEventEntity project = latest(UserActivityType.USER_MUTATION, "projects.update");
        UserActivityEventEntity provider = latest(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.scm_providers.update");
        assertThat(project.getEntityId()).isEqualTo("[REDACTED:github_token]-opaque-tail").doesNotContain("ghp_");
        assertThat(project.getHttpPath()).isEqualTo("/api/projects/" + project.getEntityId());
        // усечение до 128 знаков раньше резало JWT так, что его уже нельзя было узнать
        assertThat(provider.getEntityId()).isEqualTo("[REDACTED:jwt]");
        assertThat(provider.getHttpPath()).isEqualTo("/api/settings/scm-providers/[REDACTED:jwt]");
    }

    @Test
    void executorOfAnApiKeyRequestIsMaskedAndKeepsItsKind() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String plaintext = createApiKey("ci-window pw=hunter2 tok=opaquecanary1", projectId);

        mockMvc.perform(get("/api/external/v1/ping").header("Authorization", "ApiKey " + plaintext))
                .andExpect(status().is4xxClientError());

        awaitCount(UserActivityType.API_KEY_USED, 1);
        UserActivityEventEntity used = eventsOf(UserActivityType.API_KEY_USED).get(0);
        // приставка «api_key:» — вид исполнителя, а не назначение секрета: она остаётся, маскируется только имя ключа
        assertThat(used.getOnBehalfOf()).isEqualTo("api_key:ci-window [redacted] [redacted]");
        assertThat(used.getOnBehalfOf()).doesNotContain("hunter2").doesNotContain("opaquecanary1");
    }

    @Test
    void apiKeyNameWithASecretAssignmentIsMaskedInTheJournalAndTheApplicationLog() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(ApiKeyService.class);
        Level level = logger.getLevel();
        logger.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            createApiKey("r4Bkey pk=r4Bkeytok_1", newProject());
            // отклонённая попытка завести ключ называет то же имя в details
            mockMvc.perform(json(post("/api/settings/api-keys"), adminToken()).content(objectMapper.writeValueAsString(Map.of(
                    "name", "r4Bkey pk=r4Bkeytok_1", "allowed_project_ids", List.of()))))
                    .andExpect(status().is4xxClientError());

            // события о создании ключа и об отклонённой попытке заводит перехватчик: обе — того же действия
            awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 2);
            List<UserActivityEventEntity> rows = new ArrayList<>(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED));

            // ни имя ключа, ни присвоение секрета — ни в одной текстовой колонке: имя вводит пользователь,
            // журнал его не хранит вовсе
            assertThat(rows).hasSize(2).allSatisfy(event -> assertThat(textOf(event))
                    .doesNotContain("r4Bkey").doesNotContain("r4Bkeytok"));
            assertThat(rows).extracting(UserActivityEventEntity::getAction).containsOnly("settings.api_keys.create");
            // объект события — раздел настроек: ответ входа ключа не называет идентификатор ключа
            assertThat(rows).allSatisfy(event -> {
                assertThat(event.getEntityType()).isEqualTo("system_settings");
                assertThat(event.getEntityId()).isEqualTo("api-keys");
                assertThat(event.getEntityTitleSnapshot()).isEqualTo("api-keys");
            });
            // журнал приложения называет только идентификатор ключа: имя вводит пользователь, в нём бывает
            // секрет, и служба его не пишет; событию имя даёт журнал — уже маскированным
            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anySatisfy(message -> assertThat(message).contains("API key created").contains("id=")
                    .doesNotContain("r4Bkey"));
            assertThat(messages).allSatisfy(message -> assertThat(message).doesNotContain("r4Bkeytok"));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }

    /** Весь текст строки журнала, куда мог бы попасть секрет или содержание тела: заголовок, детали, ошибка, актёр, путь. */
    private static String journalText(UserActivityEventEntity event) {
        // разделитель — не перевод строки: колонки проверяются на отсутствие переводов строки
        return String.join(" | ", event.getEntityTitleSnapshot(), event.getDetailsJson(), event.getErrorMessage(),
                event.getOnBehalfOf(), event.getHttpPath());
    }

    /** Заголовок объекта, детали и текст ошибки — всё, куда попадает имя ключа. */
    private static String textOf(UserActivityEventEntity event) {
        return String.join("\n", event.getEntityTitleSnapshot(), event.getDetailsJson(), event.getErrorMessage(),
                event.getOnBehalfOf());
    }

    @Test
    void freeTextOfTheBodyIsNotJournaledWithTheChange() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String description = "v2 project. json={\"api_token\": \"canary-api-token\", \"token\": \"canary-json-token\"}"
                + " bare \"cookie\": \"canary-cookie-value\" done";

        // запрос изменения успешен — событие обязано быть; описание — содержимое тела, журнал его не читает
        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("description", description, "resource_version", 0))))
                .andExpect(status().isOk());
        UserActivityEventEntity event = awaitEntityEvent(UserActivityType.USER_MUTATION, projectId, 1);
        assertThat(event.getAction()).isEqualTo("projects.update");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getEntityTitleSnapshot()).isNull();
        assertThat(journalText(event)).doesNotContain("v2 project").doesNotContain("description").doesNotContain("canary-");
    }

    @Test
    void serverHeadersAndVariablesAreNotJournaledOnCreateUpdateAndDelete() throws Exception {
        String adminToken = adminToken();
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        // значения без формы секрета: узнаются только по имени заголовка и переменной
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer(name, "CANARY-HDR-OLD", "CANARY-ENV-OLD", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());

        UserActivityEventEntity created = awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 1);
        assertThat(created.getAction()).isEqualTo("settings.mcp_servers.create");
        assertThat(created.getEntityType()).isEqualTo("mcp_server");
        assertThat(created.getEntityId()).isEqualTo(serverId.toString());
        assertThat(created.getResult()).isEqualTo(ActivityResult.SUCCESS);
        // конфигурация — содержимое сервера: журнал хранит факт действия, а не значения заголовков и переменных
        assertThat(journalText(created)).doesNotContain("config").doesNotContain("CANARY-");

        // сохранение с другими значениями секретных имён и то же самое сохранение — оба события
        JsonNode updated = server;
        for (int attempt = 0; attempt < 2; attempt++) {
            updated = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + serverId), adminToken)
                            .content(objectMapper.writeValueAsString(mcpServer(name, "CANARY-HDR-NEW", "CANARY-ENV-NEW",
                                    updated.path("resource_version").asLong()))))
                    .andExpect(status().isOk()).andReturn());
        }
        List<UserActivityEventEntity> updates = List.of(
                awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 3),
                awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 2));
        assertThat(updates).extracting(UserActivityEventEntity::getAction)
                .containsOnly("settings.mcp_servers.update");
        assertThat(updates).allSatisfy(event -> assertThat(journalText(event))
                .doesNotContain("CANARY-").doesNotContain("\"value\"").doesNotContain("\"config\"")
                .doesNotContain("key_replaced").doesNotContain("\"changes\""));

        mockMvc.perform(json(delete("/api/settings/mcp-servers/" + serverId), adminToken)
                        .queryParam("resource_version", String.valueOf(updated.path("resource_version").asLong())))
                .andExpect(status().isNoContent());
        UserActivityEventEntity removed = awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 4);
        assertThat(removed.getAction()).isEqualTo("settings.mcp_servers.delete");
        assertThat(removed.getStatusCode()).isEqualTo(204);
        // создание, два изменения и удаление — ни в одной строке нет значения, даже под видом снимка
        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId)).hasSize(4).allSatisfy(event -> {
            assertThat(journalText(event)).doesNotContain("CANARY-").doesNotContain("\"before\"")
                    .doesNotContain("\"after\"").doesNotContain("\"created\"");
            assertThat(event.getEntityTitleSnapshot()).isNull();
        });
    }

    /** Направление включения называет тело: тот же маршрут служит включению и отключению. */
    @Test
    void serverEnableAndDisableAreToldApartByTheBody() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        JsonNode server = data(mockMvc.perform(json(post("/api/projects/" + projectId + "/mcp-servers"), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer("mcp-" + UUID.randomUUID(), "k", "p", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());
        String route = "/api/projects/" + projectId + "/mcp-servers/" + serverId + "/enabled";

        JsonNode enabled = data(mockMvc.perform(json(patch(route), adminToken).content(
                        "{\"enabled\":true,\"resource_version\":" + server.path("resource_version").asLong() + "}"))
                .andExpect(status().isOk()).andReturn());
        mockMvc.perform(json(patch(route), adminToken).content(
                        "{\"enabled\":false,\"resource_version\":" + enabled.path("resource_version").asLong() + "}"))
                .andExpect(status().isOk());

        awaitEntityEvent(UserActivityType.USER_MUTATION, serverId, 3);
        assertThat(eventsOf(UserActivityType.USER_MUTATION, serverId)).extracting(UserActivityEventEntity::getAction)
                .containsExactly("projects.mcp_servers.disable", "projects.mcp_servers.enable", "projects.mcp_servers.create");
    }

    @Test
    void serverConfigurationWithOpenValuesIsJournaledWithoutSecretsOnBothLevels() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        // запрос с тренажёта: ключ в заголовке и в PEM, токен в пути адреса и в подписи запроса
        String url = "https://r4bait.example/v1/r4Bpath_Tk3n/hook?sig=r4Bsig_S1g&pw=r4Bqpw_Q&pk=r4Bqpk_K&token=r4Bqtok_T";
        assertServerJournaledWithoutSecrets(adminToken, "/api/settings/mcp-servers", UserActivityType.ADMIN_SETTINGS_CHANGED, url);
        assertServerJournaledWithoutSecrets(adminToken, "/api/projects/" + projectId + "/mcp-servers",
                UserActivityType.USER_MUTATION, url);
    }

    /** Создание, изменение и удаление сервера по маршруту {@code base}: ни одна из трёх строк не называет секрет запроса. */
    private void assertServerJournaledWithoutSecrets(String adminToken, String base, UserActivityType type, String url)
            throws Exception {
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = data(mockMvc.perform(json(post(base), adminToken)
                        .content(objectMapper.writeValueAsString(standServer(name, url, "r4Bapikey_V1", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());
        JsonNode updated = data(mockMvc.perform(json(put(base + "/" + serverId), adminToken)
                        .content(objectMapper.writeValueAsString(standServer(name, url.replace("r4Bpath_Tk3n", "r4Bpath_Tk3m"),
                                "r4Bapikey_V2", server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());
        mockMvc.perform(json(delete(base + "/" + serverId), adminToken)
                        .queryParam("resource_version", String.valueOf(updated.path("resource_version").asLong())))
                .andExpect(status().isNoContent());

        awaitEntityEvent(type, serverId, 3);
        List<UserActivityEventEntity> rows = eventsOf(type, serverId);
        assertThat(rows).extracting(UserActivityEventEntity::getAction)
                .containsExactly(nth(base) + ".delete", nth(base) + ".update", nth(base) + ".create");
        assertThat(rows).allSatisfy(event -> {
            assertThat(event.getStatusCode()).isBetween(200, 299);
            assertThat(event.getEntityType()).isEqualTo("mcp_server");
            assertThat(event.getEntityTitleSnapshot()).isNull();
            // ни одна из трёх строк не содержит ни одного секрета запроса — в деталях, в пути, в заголовке объекта
            assertThat(journalText(event))
                    .doesNotContain("r4Bpath_Tk3n").doesNotContain("r4Bpath_Tk3m").doesNotContain("r4Bsig_S1g")
                    .doesNotContain("r4Bqpw_Q").doesNotContain("r4Bqpk_K").doesNotContain("r4Bqtok_T")
                    .doesNotContain("r4Bapikey_").doesNotContain("r4Bmcpopen_").doesNotContain("r4Bmcpdesc_")
                    .doesNotContain("r4Bmcpjson_").doesNotContain("r4Bcustom_V1").doesNotContain("\"value\"")
                    .doesNotContain("MIIEow").doesNotContain("BEGIN PRIVATE KEY");
            assertThat(journalText(event)).doesNotContain("\"config\"").doesNotContain("\"connection\"")
                    .doesNotContain("\"headers\"").doesNotContain("\"environment\"").doesNotContain("\"before\"")
                    .doesNotContain("\"after\"").doesNotContain("\"created\"").doesNotContain("\"changes\"")
                    .doesNotContain("key_replaced").doesNotContain("url_changed");
        });
    }

    /** Член имени действия, которым маршрут называет сущность: {@code mcp-servers} → {@code mcp_servers}. */
    private static String nth(String base) {
        String last = base.substring(base.lastIndexOf('/') + 1);
        return (base.contains("/projects/") ? "projects." : "settings.") + last.replace('-', '_');
    }

    @Test
    void lineBreaksDoNotSurviveInNamesAndErrorTexts() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        // строка, похожая на запись журнала, и знак подмены направления письма
        String forged = "\n2026-12-17T10:00:00Z;DELETE;admin;ok;\u202E";

        // название сущности вводит пользователь: журнал состояние не читает — введённый текст в строку не попадает
        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Masked" + forged, "resource_version", 0))))
                .andExpect(status().isOk());
        UserActivityEventEntity renamed = awaitEntityEvent(UserActivityType.USER_MUTATION, projectId, 1);
        assertThat(renamed.getEntityTitleSnapshot()).isNull();
        assertThat(renamed.getDetailsJson()).doesNotContain("Masked").doesNotContain("\n2026").doesNotContain("\u202E");

        // отображаемое имя учётной записи: имя в событии входа — одной строкой
        String username = "lb" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(Map.of(
                "username", username, "display_name", "Bob" + forged, "password", PASSWORD,
                "team_role", "DEV", "team_id", Project.DEFAULT_TEAM_ID))))
                .andExpect(status().isCreated());
        MvcResult loginResult = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        String token = objectMapper.readTree(loginResult.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .path("data").path("token").asText();
        // строку входа пишет перехватчик по итогу запроса: отображаемого имени в ней нет, сессия — отпечаток токена
        UserActivityEventEntity login = awaitLoginOf(username);
        assertThat(login.getSessionId()).isEqualTo(ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint.token(token));
        assertThat(journalText(login)).doesNotContain("password123").doesNotContain("\n").doesNotContain("\r");
        // отображаемое имя, которое ввёл пользователь, — в строке создания учётной записи, одной строкой
        assertThat(journalText(latest(UserActivityType.ADMIN_USER_CHANGED, "admin.users.create")))
                .doesNotContain("\n").doesNotContain("\r");

        // текст ошибки из нескольких строк — сообщение синтаксического анализатора YAML — одной строкой
        mockMvc.perform(json(post("/api/projects/" + projectId + "/external-gates/adapters"), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("providerType", "jenkins", "displayName", "Broken",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: u\n  : x\n",
                                "secretInput", "test-token", "activate", false))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity failed = awaitAction("projects.external_gates.adapters.create");
        assertThat(failed.getErrorMessage()).isNull();
        assertThat(failed.getResult()).isEqualTo(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE);
    }

    private UUID sessionIdOf(String username) {
        return jdbcTemplate.queryForObject(
                "SELECT s.id FROM sessions s JOIN users u ON u.id = s.user_id WHERE u.username = ?", UUID.class, username);
    }

    /** Ждёт событие с таким действием — самое свежее из них. */
    private UserActivityEventEntity awaitAction(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityType type : List.of(UserActivityType.USER_MUTATION, UserActivityType.ADMIN_SETTINGS_CHANGED)) {
                UserActivityEventEntity found = eventsOf(type).stream().filter(event -> action.equals(event.getAction()))
                        .findFirst().orElse(null);
                if (found != null) {
                    return found;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no event of action " + action);
    }

    private static final String STAND_PEM = "-----BEGIN PRIVATE KEY-----\nMIIEowCANARY\n-----END PRIVATE KEY-----";

    /** Конфигурация сервера в форме запроса с тренажёра; {@code apiKeyValue} — значение заголовка x-api-key. */
    private static Map<String, Object> standServer(String name, String url, String apiKeyValue, Long resourceVersion) {
        Map<String, Object> server = new java.util.LinkedHashMap<>();
        server.put("canonical_name", name);
        server.put("description", "tok=r4Bmcpdesc_1 {\"password\": \"r4Bmcpjson_1\", \"model\": \"x\"}");
        server.put("enabled", false);
        server.put("config", Map.of(
                "connection", Map.of("type", "REMOTE_ENDPOINT", "url", url, "auth", Map.of("type", "NONE")),
                "headers", List.of(
                        Map.of("name", "x-api-key", "value", Map.of("kind", "PLAIN", "value", apiKeyValue)),
                        Map.of("name", "private-key", "value", Map.of("kind", "PLAIN", "value", STAND_PEM)),
                        Map.of("name", "x-r4Bcustom-hdr", "value", Map.of("kind", "PLAIN", "value", "r4Bcustom_V1"))),
                "environment", List.of(
                        Map.of("name", "r4BENV_TOKEN", "value", Map.of("kind", "PLAIN", "value", "pw=r4Bmcpopen_V1")))));
        if (resourceVersion != null) {
            server.put("resource_version", resourceVersion);
        }
        return server;
    }

    @Test
    void settingsNamedAfterTokensAreWrittenAsFactsNotValues() throws Exception {
        String adminToken = adminToken();
        JsonNode before = data(mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn());
        try {
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken)
                    .content(objectMapper.writeValueAsString(Map.of(
                            "assistant_staleness_margin_tokens", 130_001, "assistant_chars_per_token", 5))))
                    .andExpect(status().isOk());
            // то же самое сохранение ничему не помешало: запрос изменения успешен — событие обязано быть
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken)
                    .content(objectMapper.writeValueAsString(Map.of(
                            "assistant_staleness_margin_tokens", 130_001, "assistant_chars_per_token", 5))))
                    .andExpect(status().isOk());
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken)
                    .content("{\"git_ssh_passphrase\":\"canary-passphrase-" + suffix + "\","
                            + "\"git_certificate_key\":\"canary-raw-key-" + suffix + "\"}"))
                    .andExpect(status().isOk());

            awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 3);
            List<UserActivityEventEntity> events = eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED);
            assertThat(events).extracting(UserActivityEventEntity::getAction).containsExactly(
                    "settings.catalog.update", "settings.runtime.update", "settings.runtime.update");
            assertThat(events).allSatisfy(event -> {
                assertThat(event.getEntityType()).isEqualTo("system_settings");
                assertThat(event.getStatusCode()).isEqualTo(200);
                // значения настроек — содержимое, не параметр: журнал хранит факт сохранения без чисел и без разницы
                assertThat(journalText(event)).doesNotContain("130001")
                        .doesNotContain("\"old\"").doesNotContain("\"new\"").doesNotContain("\"changes\"");
            });
            UserActivityEventEntity catalog = latest(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.catalog.update");
            assertThat(catalog.getEntityId()).isEqualTo("catalog");
            // секретная настройка не читается ни значением, ни маской-подменой: в событии только факт
            assertThat(journalText(catalog)).doesNotContain("canary-").doesNotContain("passphrase")
                    .doesNotContain("certificate_key");
            // закрытый ключ клиентского сертификата лежит в базе так же, как и без журнала; событие его не показывает
            String storedKey = jdbcTemplate.queryForObject(
                    "SELECT setting_value FROM system_settings WHERE setting_key = ?", String.class,
                    ru.hgd.sdlc.application.settings.SettingsService.CATALOG_GIT_CERTIFICATE_KEY);
            assertThat(storedKey).isNotBlank();
            assertThat(journalText(catalog)).doesNotContain(storedKey);
        } finally {
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken)
                    .content("{\"git_ssh_passphrase\":\"\",\"git_certificate_key\":\"\"}")).andExpect(status().isOk());
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken).content(objectMapper.writeValueAsString(Map.of(
                    "assistant_staleness_margin_tokens", before.path("assistant_staleness_margin_tokens").asInt(),
                    "assistant_chars_per_token", before.path("assistant_chars_per_token").asInt()))))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void clientCertificateIsJournaledAsAFactWithoutItsContent() throws Exception {
        String adminToken = adminToken();
        String certificate = "-----BEGIN CERTIFICATE-----\nMIICanaryCertificateBody\n-----END CERTIFICATE-----";
        try {
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken)
                            .content(objectMapper.writeValueAsString(Map.of("git_certificate", certificate))))
                    .andExpect(status().isOk());

            UserActivityEventEntity event = awaitAction("settings.catalog.update");
            assertThat(event.getEventType()).isEqualTo(UserActivityType.ADMIN_SETTINGS_CHANGED);
            assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
            // сертификат — содержимое настройки, а не её параметр: виден только факт сохранения
            assertThat(journalText(event)).doesNotContain("MIICanary").doesNotContain("BEGIN CERTIFICATE")
                    .doesNotContain("certificate").doesNotContain("\"changed\"");
        } finally {
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken).content("{\"git_certificate\":\"\"}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void credentialSchemesInTheUserAgentAreMaskedInTheStoredRow() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        // строка агента приходит такой, какой её прислал клиент: ключ с сокращённым именем и схемы учётных данных
        String agent = "probe-agent pat=CANARYpatvalue1234567890 Token CANARYtokenvalue12345 Basic CANARYbasicvalue123";

        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken).header("User-Agent", agent)
                        .content("{\"description\":\"agent\",\"resource_version\":0}"))
                .andExpect(status().isOk());

        UserActivityEventEntity event = awaitEntityEvent(projectId);
        assertThat(event.getUserAgent()).isEqualTo("probe-agent [redacted] Token [redacted] Basic [redacted]");
        assertThat(textOf(event) + event.getUserAgent() + event.getHttpPath()).doesNotContain("CANARY");
    }

    /** Сохранение сервера с теми же значениями — успешный запрос изменения: событие пишется и без разницы состояний. */
    @Test
    void unchangedServerSaveIsStillAnEvent() throws Exception {
        String adminToken = adminToken();
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer("mcp-" + UUID.randomUUID(), "k", "p", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());

        JsonNode updated = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + serverId), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer(
                                server.path("canonical_name").asText(), "k", "p", server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());
        UserActivityEventEntity event = awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 2);

        assertThat(event.getAction()).isEqualTo("settings.mcp_servers.update");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getEntityId()).isEqualTo(serverId.toString());
        assertThat(journalText(event)).isNotEqualTo("{\"_truncated\":true}").doesNotContain("\"effect\"");
        assertThat(journalText(event).length()).isLessThanOrEqualTo(16_000);
    }

    // ---------- helpers ----------

    private static Map<String, Object> mcpServer(String name, String headerValue, String passwordValue, Long resourceVersion) {
        Map<String, Object> server = new java.util.LinkedHashMap<>();
        server.put("canonical_name", name);
        server.put("enabled", false);
        server.put("config", Map.of(
                "connection", Map.of("type", "REMOTE_ENDPOINT", "url", "https://mcp.example.test/mcp"),
                "headers", List.of(
                        Map.of("name", "X-Api-Key", "value", Map.of("kind", "PLAIN", "value", headerValue)),
                        Map.of("name", "X-Trace", "value", Map.of("kind", "PLAIN", "value", "on"))),
                "environment", List.of(
                        Map.of("name", "DB_PASSWORD", "value", Map.of("kind", "PLAIN", "value", passwordValue)),
                        Map.of("name", "DEPLOY_KEY", "value", Map.of("kind", "PLAIN", "value", "CANARY-RAW-KEY-0123456789")),
                        Map.of("name", "REGION", "value", Map.of("kind", "PLAIN", "value", "eu")))));
        if (resourceVersion != null) {
            server.put("resource_version", resourceVersion);
        }
        return server;
    }

    /** Ждёт не меньше count событий типа об этой сущности и возвращает самое свежее из них. */
    /** Событие входа учётной записи: его пишет перехватчик, актёр — вошедшая учётная запись. */
    private UserActivityEventEntity awaitLoginOf(String username) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.LOGIN)) {
                if (username.equals(event.getUserId())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no LOGIN event of " + username + " within " + AWAIT_TIMEOUT_SECONDS + "s");
    }

    private UserActivityEventEntity awaitEntityEvent(UserActivityType type, UUID entityId, int count)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type, entityId).size() >= count) {
                // журнал читается от нового к старому
                return eventsOf(type, entityId).get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("fewer than " + count + " " + type + " events of entity " + entityId);
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type, UUID entityId) {
        return eventsOf(type).stream().filter(event -> entityId.toString().equals(event.getEntityId())).toList();
    }

    private UUID newProject() {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Masking " + projectId).description("unchanged")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        return projectId;
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String createApiKey(String name, UUID projectId) throws Exception {
        MvcResult result = mockMvc.perform(json(post("/api/settings/api-keys"), adminToken())
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(projectId.toString())))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("api_key").asText();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return objectMapper.readTree(event.getDetailsJson());
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Самое свежее событие типа с таким действием: журнал читается от нового к старому. */
    private UserActivityEventEntity latest(UserActivityType type, String action) {
        return eventsOf(type).stream().filter(event -> action.equals(event.getAction())).findFirst()
                .orElseThrow(() -> new AssertionError("event not found: " + action + " in "
                        + eventsOf(type).stream().map(event -> event.getAction()).toList()));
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

    private void awaitCount(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
    }
}
