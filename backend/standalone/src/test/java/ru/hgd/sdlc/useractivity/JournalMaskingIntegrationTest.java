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
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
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
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Маскировка на настоящем конвейере запроса: то, что попадает в строку журнала из пути, из имени
 * ключа, из свободного текста и из настроек, проверяется по записанной строке, а не по санитайзеру.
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
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private ProjectRepository projectRepository;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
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

            // ключ показывается один раз в ответе: события о его создании пишет служба, а не перехватчик
            awaitCount(UserActivityType.SECRET_VIEW, 2);
            List<UserActivityEventEntity> rows = new ArrayList<>(eventsOf(UserActivityType.SECRET_VIEW));

            // заголовок объекта и поле имени — без присвоения секрета
            assertThat(rows).hasSize(2).allSatisfy(event -> assertThat(textOf(event)).doesNotContain("r4Bkeytok"));
            assertThat(rows).allSatisfy(event -> assertThat(event.getEntityTitleSnapshot()).isEqualTo("r4Bkey [redacted]"));
            assertThat(rows).anySatisfy(event -> assertThat(event.getDetailsJson()).contains("\"name\":\"r4Bkey [redacted]\""));
            // журнал приложения — тем же маскированным именем
            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anySatisfy(message -> assertThat(message).contains("API key created").contains("name=r4Bkey [redacted]"));
            assertThat(messages).allSatisfy(message -> assertThat(message).doesNotContain("r4Bkeytok"));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }

    /** Заголовок объекта, детали и текст ошибки — всё, куда попадает имя ключа. */
    private static String textOf(UserActivityEventEntity event) {
        return String.join("\n", event.getEntityTitleSnapshot(), event.getDetailsJson(), event.getErrorMessage(),
                event.getOnBehalfOf());
    }

    @Test
    void jsonInsideFreeTextIsMaskedByItsKeys() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String description = "v2 project. json={\"api_token\": \"canary-api-token\", \"token\": \"canary-json-token\"}"
                + " sep={\"x-api-key\": \"canary-xapikey\", \"private-key\": \"canary-privkey\"}"
                + " str={\"token\": \"canary-strtok\", \"password\": \"canary-strpw\"}"
                + " bare \"cookie\": \"canary-cookie-value\" done";

        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken)
                .content(objectMapper.writeValueAsString(Map.of("description", description, "resource_version", 0))))
                .andExpect(status().isOk());

        String stored = details(awaitEntityEvent(projectId)).at("/changes/description/new").asText();
        // секретные ключи внутри JSON маскируются поимённо, остальной текст остаётся буква в букву
        assertThat(stored).isEqualTo("v2 project. json={\"api_token\":\"[redacted]\",\"token\":\"[redacted]\"}"
                + " sep={\"x-api-key\":\"[redacted]\",\"private-key\":\"[redacted]\"}"
                + " str={\"token\":\"[redacted]\",\"password\":\"[redacted]\"}"
                + " bare \"cookie\": [redacted] done");
    }

    @Test
    void plainServerValuesLookingLikeCredentialsAreMasked() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        Map<String, Object> config = Map.of(
                "connection", Map.of("type", "REMOTE_ENDPOINT", "url", "https://mcp.example.test/mcp"),
                "headers", List.of(
                        Map.of("name", "X-Note", "value", Map.of("kind", "PLAIN", "value", "pw=hunter2 phrase")),
                        Map.of("name", "X-Env", "value", Map.of("kind", "PLAIN", "value", "tok=opaquecanary2")),
                        Map.of("name", "X-Trace", "value", Map.of("kind", "PLAIN", "value", "on"))));
        MvcResult result = mockMvc.perform(json(post("/api/projects/" + projectId + "/mcp-servers"), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("canonical_name", "mcp-" + UUID.randomUUID(),
                                "description", "mcp json={\"token\": \"canary-description-token\"}", "enabled", false,
                                "config", config))))
                .andExpect(status().isCreated()).andReturn();
        UUID serverId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());

        JsonNode created = details(awaitEntityEvent(serverId)).path("created");
        // вид значения важнее заявленного уровня доступа PLAIN
        assertThat(created.path("config.headers").path("X-Note").path("value").asText()).isEqualTo("[redacted] phrase");
        assertThat(created.path("config.headers").path("X-Env").path("value").asText()).isEqualTo("[redacted]");
        assertThat(created.path("description").asText()).isEqualTo("mcp json={\"token\":\"[redacted]\"}");
        // действительно открытое значение читается
        assertThat(created.path("config.headers").path("X-Trace").path("value").asText()).isEqualTo("on");
    }

    @Test
    void plainValuesOfServerHeadersAndVariablesAreMaskedByTheirName() throws Exception {
        String adminToken = adminToken();
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        // значения без формы секрета: узнаются только по имени заголовка и переменной
        JsonNode server = data(mockMvc.perform(json(post("/api/settings/mcp-servers"), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer(name, "CANARY-HDR-OLD", "CANARY-ENV-OLD", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());

        JsonNode created = details(awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 1)).path("created");
        assertThat(created.path("config.headers").path("X-Api-Key").asText()).isEqualTo("[redacted]");
        assertThat(created.path("config.environment").path("DB_PASSWORD").asText()).isEqualTo("[redacted]");
        assertThat(created.path("config.headers").path("X-Trace").path("value").asText()).isEqualTo("on");
        assertThat(created.path("config.environment").path("REGION").path("value").asText()).isEqualTo("eu");

        JsonNode updated = data(mockMvc.perform(json(put("/api/settings/mcp-servers/" + serverId), adminToken)
                        .content(objectMapper.writeValueAsString(mcpServer(name, "CANARY-HDR-NEW", "CANARY-ENV-NEW",
                                server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());
        JsonNode changes = details(awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 2)).path("changes");
        assertThat(changes.path("config.headers.X-Api-Key.value").asText()).isEqualTo("[redacted]");
        assertThat(changes.path("config.environment.DB_PASSWORD.value").asText()).isEqualTo("[redacted]");

        mockMvc.perform(json(delete("/api/settings/mcp-servers/" + serverId), adminToken)
                        .queryParam("resource_version", String.valueOf(updated.path("resource_version").asLong())))
                .andExpect(status().isNoContent());
        JsonNode before = details(awaitEntityEvent(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId, 3)).path("before");
        assertThat(before.path("config.headers").path("X-Api-Key").asText()).isEqualTo("[redacted]");
        assertThat(before.path("config.environment").path("DB_PASSWORD").asText()).isEqualTo("[redacted]");
        // создание, изменение и удаление — ни в одной строке нет значения уровня PLAIN
        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED, serverId))
                .hasSize(3).allSatisfy(event -> assertThat(event.getDetailsJson()).doesNotContain("CANARY-"));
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

    /** Создание, изменение и удаление сервера по маршруту {@code base}: в created, changes и before нет секретов. */
    private void assertServerJournaledWithoutSecrets(String adminToken, String base, UserActivityType type, String url)
            throws Exception {
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode server = data(mockMvc.perform(json(post(base), adminToken)
                        .content(objectMapper.writeValueAsString(standServer(name, url, "r4Bapikey_V1", null))))
                .andExpect(status().isCreated()).andReturn());
        UUID serverId = UUID.fromString(server.path("id").asText());

        JsonNode created = details(awaitEntityEvent(type, serverId, 1)).path("created");
        // адрес — место назначения: токен в пути и подпись в запросе в журнал не попадают
        JsonNode connection = created.path("config.connection");
        assertThat(connection.path("scheme").asText()).isEqualTo("https");
        assertThat(connection.path("host").asText()).isEqualTo("r4bait.example");
        assertThat(connection.path("path_chars").asInt()).isEqualTo(21);
        assertThat(connection.path("has_query").asBoolean()).isTrue();
        assertThat(connection.has("url")).isFalse();
        // значение по имени секрета маскируется и при заявленном уровне PLAIN
        assertThat(created.path("config.headers").path("x-api-key").asText()).isEqualTo("[redacted]");
        assertThat(created.path("config.headers").path("private-key").asText()).isEqualTo("[redacted]");
        assertThat(created.path("config.environment").path("r4BENV_TOKEN").asText()).isEqualTo("[redacted]");
        // открытое значение без формы секрета читается: так его и объявили
        assertThat(created.path("config.headers").path("x-r4Bcustom-hdr").path("value").asText()).isEqualTo("r4Bcustom_V1");

        // токен в пути заменён другим той же длины: виден факт замены адреса; замена ключа заголовка — разницей с маскировкой
        JsonNode updated = data(mockMvc.perform(json(put(base + "/" + serverId), adminToken)
                        .content(objectMapper.writeValueAsString(standServer(name, url.replace("r4Bpath_Tk3n", "r4Bpath_Tk3m"),
                                "r4Bapikey_V2", server.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn());
        JsonNode update = details(awaitEntityEvent(type, serverId, 2));
        assertThat(update.path("url_changed").asBoolean()).isTrue();
        assertThat(update.path("changes").path("config.headers.x-api-key.value").asText()).isEqualTo("[redacted]");

        mockMvc.perform(json(delete(base + "/" + serverId), adminToken)
                        .queryParam("resource_version", String.valueOf(updated.path("resource_version").asLong())))
                .andExpect(status().isNoContent());
        JsonNode before = details(awaitEntityEvent(type, serverId, 3)).path("before");
        assertThat(before.path("config.connection").path("host").asText()).isEqualTo("r4bait.example");
        assertThat(before.path("config.headers").path("x-api-key").asText()).isEqualTo("[redacted]");

        // ни одна из трёх строк не содержит ни одного секрета запроса
        assertThat(eventsOf(type, serverId)).hasSize(3).allSatisfy(event -> assertThat(textOf(event) + event.getDetailsJson())
                .doesNotContain("r4Bpath_Tk3n").doesNotContain("r4Bsig_S1g").doesNotContain("r4Bqpw_Q")
                .doesNotContain("r4Bqpk_K").doesNotContain("r4Bqtok_T").doesNotContain("r4Bapikey_")
                .doesNotContain("r4Bmcpopen_").doesNotContain("r4Bmcpdesc_").doesNotContain("r4Bmcpjson_")
                .doesNotContain("MIIEow"));
    }

    @Test
    void lineBreaksDoNotSurviveInSnapshotsAndErrorTexts() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        // строка, похожая на запись журнала, и знак подмены направления письма
        String forged = "\n2026-12-17T10:00:00Z;DELETE;admin;ok;\u202E";

        // название сущности вводит пользователь
        mockMvc.perform(json(patch("/api/projects/" + projectId), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Masked" + forged, "resource_version", 0))))
                .andExpect(status().isOk());
        UserActivityEventEntity renamed = awaitEntityEvent(UserActivityType.USER_MUTATION, projectId, 1);
        assertThat(renamed.getEntityTitleSnapshot()).isEqualTo("Masked2026-12-17T10:00:00Z;DELETE;admin;ok;");
        // в деталях перевод строки остаётся только экранированным знаком JSON — не своей строкой
        assertThat(renamed.getDetailsJson()).contains("\"new\":\"Masked\\n2026-12-17T10:00:00Z;DELETE;admin;ok;");

        // отображаемое имя учётной записи: снимок имени в событии входа — одной строкой
        String username = "lb" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(Map.of(
                "username", username, "display_name", "Bob" + forged, "password", PASSWORD,
                "team_role", "DEV", "team_id", Project.DEFAULT_TEAM_ID))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk());
        UserActivityEventEntity login = awaitEntityEvent(UserActivityType.LOGIN, sessionIdOf(username), 1);
        assertThat(login.getUsernameSnapshot()).isEqualTo("Bob2026-12-17T10:00:00Z;DELETE;admin;ok;");

        // текст ошибки из нескольких строк — сообщение синтаксического анализатора YAML — одной строкой
        mockMvc.perform(json(post("/api/projects/" + projectId + "/external-gates/adapters"), adminToken)
                        .content(objectMapper.writeValueAsString(Map.of("providerType", "jenkins", "displayName", "Broken",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: u\n  : x\n",
                                "secretInput", "test-token", "activate", false))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity failed = awaitAction("projects.external_gates.adapters.create");
        assertThat(failed.getErrorMessage()).startsWith("Adapter config YAML is invalid:").doesNotContain("\n");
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
    void settingsNamedAfterTokensStayReadableWhenTheirValueIsANumber() throws Exception {
        String adminToken = adminToken();
        JsonNode before = data(mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn());
        try {
            int margin = 130000 + new java.util.Random().nextInt(90000);
            int chars = 2 + new java.util.Random().nextInt(15);
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken)
                    .content("{\"assistant_staleness_margin_tokens\":" + margin + ",\"assistant_chars_per_token\":" + chars + "}"))
                    .andExpect(status().isOk());
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken)
                    .content("{\"assistant_staleness_margin_tokens\":" + (margin + 1) + ",\"assistant_chars_per_token\":" + (chars + 1) + "}"))
                    .andExpect(status().isOk());
            // значения уникальны для прогона: повтор уже сохранённого значения — не изменение, и события не даёт
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken)
                    .content("{\"git_ssh_passphrase\":\"canary-passphrase-" + suffix + "\","
                            + "\"git_certificate_key\":\"canary-raw-key-" + suffix + "\"}"))
                    .andExpect(status().isOk());

            awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 3);
            UserActivityEventEntity counters = eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                    .filter(event -> "settings.runtime.update".equals(event.getAction()))
                    .filter(event -> event.getDetailsJson() != null && event.getDetailsJson().contains(String.valueOf(margin + 1)))
                    .findFirst().orElseThrow();
            JsonNode diff = details(counters);
            assertThat(diff.at("/runtime.assistant_staleness_margin_tokens/old").asText()).isEqualTo(String.valueOf(margin));
            assertThat(diff.at("/runtime.assistant_staleness_margin_tokens/new").asText()).isEqualTo(String.valueOf(margin + 1));
            assertThat(diff.at("/runtime.assistant_chars_per_token/old").asText()).isEqualTo(String.valueOf(chars));
            assertThat(diff.at("/runtime.assistant_chars_per_token/new").asText()).isEqualTo(String.valueOf(chars + 1));
            // секретная настройка по-прежнему видна только фактом изменения
            UserActivityEventEntity catalog = latest(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.catalog.update");
            assertThat(details(catalog).path("catalog.git.ssh_passphrase").asText()).isEqualTo("[redacted]");
            assertThat(details(catalog).path("catalog.git.certificate_key").asText()).isEqualTo("[redacted]");
            assertThat(catalog.getDetailsJson()).doesNotContain("canary-");
            // закрытый ключ клиентского сертификата в базе — ссылкой на зашифрованное значение
            String storedKey = jdbcTemplate.queryForObject(
                    "SELECT setting_value FROM system_settings WHERE setting_key = ?", String.class,
                    ru.hgd.sdlc.application.settings.SettingsService.CATALOG_GIT_CERTIFICATE_KEY);
            assertThat(storedKey).startsWith("encdb://").doesNotContain("canary-");
            assertThat(catalog.getDetailsJson()).doesNotContain(storedKey);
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
    void clientCertificateIsJournaledOnlyAsAFactOfChange() throws Exception {
        String adminToken = adminToken();
        String certificate = "-----BEGIN CERTIFICATE-----\nMIICanaryCertificateBody\n-----END CERTIFICATE-----";
        try {
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken)
                            .content(objectMapper.writeValueAsString(Map.of("git_certificate", certificate))))
                    .andExpect(status().isOk());

            awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);
            UserActivityEventEntity event = latest(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.catalog.update");
            // сертификат — содержимое настройки, а не её параметр: виден только факт изменения
            assertThat(details(event).path("catalog.git.certificate").path("changed").asBoolean()).isTrue();
            assertThat(event.getDetailsJson()).doesNotContain("MIICanary").doesNotContain("BEGIN CERTIFICATE");
        } finally {
            mockMvc.perform(json(put("/api/settings/catalog"), adminToken).content("{\"git_certificate\":\"\"}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void jsonStoredAsASettingKeepsItsNonSecretKeys() throws Exception {
        String adminToken = adminToken();
        try {
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken).content(objectMapper.writeValueAsString(
                    Map.of("agent_settings_json", "{\"token\": \"canary-strtok\", \"password\": \"canary-strpw\","
                            + "\"x-api-key\": \"canary-xapikey\", \"private-key\": \"canary-privkey\","
                            + "\"note\": \"plain-note-value\", \"model\": \"qwen\"}"))))
                    .andExpect(status().isOk());

            awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);
            // настройка хранится по агентам: runtime.agent_settings_json.<агент>
            JsonNode diff = details(latest(UserActivityType.ADMIN_SETTINGS_CHANGED, "settings.runtime.update"));
            List<JsonNode> agentSettings = new ArrayList<>();
            diff.fieldNames().forEachRemaining(name -> {
                if (name.startsWith("runtime.agent_settings_json.")) {
                    agentSettings.add(diff.get(name).path("new"));
                }
            });
            assertThat(agentSettings).isNotEmpty();
            for (JsonNode change : agentSettings) {
                String stored = change.asText();
                assertThat(stored).contains("\"token\":\"[redacted]\"").contains("\"password\":\"[redacted]\"")
                        .contains("\"x-api-key\":\"[redacted]\"").contains("\"private-key\":\"[redacted]\"")
                        // за секретом не пропадают несекретные соседи
                        .contains("\"note\":\"plain-note-value\"").contains("\"model\":\"qwen\"")
                        .doesNotContain("canary-");
            }
        } finally {
            mockMvc.perform(json(put("/api/settings/runtime"), adminToken)
                    .content("{\"agent_settings_json\":\"\"}")).andExpect(status().isOk());
        }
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
                        Map.of("name", "REGION", "value", Map.of("kind", "PLAIN", "value", "eu")))));
        if (resourceVersion != null) {
            server.put("resource_version", resourceVersion);
        }
        return server;
    }

    /** Ждёт не меньше count событий типа об этой сущности и возвращает самое свежее из них. */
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
