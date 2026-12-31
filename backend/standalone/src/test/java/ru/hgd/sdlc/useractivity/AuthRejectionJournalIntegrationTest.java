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
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Отвергнутые учётные данные и запросы без входа — на настоящей цепочке безопасности и настоящей записи:
 * ответ клиенту прежний, в журнале — событие с причиной и отпечатком, без самого значения; повторы
 * сливаются по короткому окну и дописываются с числом. Доверенный прокси задан в контексте: его
 * {@code X-Request-Id} журнал хранит отдельной деталью.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "user-audit.api-key-coalesce-seconds=2",
        "user-audit.trusted-proxies=127.0.0.1"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthRejectionJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 12;
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";
    private static final String UNKNOWN_TOKEN = "00000000-0000-0000-0000-00000000dead";
    private static final String USER_AGENT = "rejection-probe/1";
    /** Окна слияния живут в памяти экземпляра дольше, чем строки в таблице между тестами: у каждого сценария свой адрес. */
    private static final String OFFICE = "203.0.113.10";
    /** Адрес запроса-барьера: строка о нём узнаётся среди прочих и не смешивается со строкой о запросе с ключом. */
    private static final String BARRIER = "203.0.113.30";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ru.hgd.sdlc.application.project.port.out.ProjectRepository projectRepository;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void unknownSessionTokenIsJournaledAsARejectedLoginAndRepeatsAreCounted() throws Exception {
        MvcResult first = mockMvc.perform(get("/api/auth/me").with(remoteAddress(OFFICE)).header("Authorization", "Bearer " + UNKNOWN_TOKEN)
                        .header("User-Agent", USER_AGENT))
                .andExpect(status().isUnauthorized()).andReturn();

        // ответ клиенту прежний — общий конверт ошибок
        assertThat(first.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("\"status\":\"error\"").contains("\"code\":\"unauthorized\"").doesNotContain("unknown_session_token");
        assertThat(first.getResponse().getHeader("X-Request-Id")).isNotBlank();
        UserActivityEventEntity rejected = awaitEvent(UserActivityType.LOGIN_FAILED, "auth.session.rejected", 1);
        assertThat(rejected.getUserId()).isEqualTo("anonymous");
        assertThat(rejected.getUsernameSnapshot()).isEqualTo("anonymous");
        assertThat(rejected.getAuthMethod()).isEqualTo("session");
        assertThat(rejected.getErrorCode()).isEqualTo("unknown_session_token");
        assertThat(rejected.getErrorMessage()).isNull();
        assertThat(rejected.getStatusCode()).isEqualTo(401);
        assertThat(rejected.getSessionId()).isNull();
        assertThat(rejected.getHttpPath()).isEqualTo("/api/auth/me");
        assertThat(rejected.getRequestId()).isEqualTo(first.getResponse().getHeader("X-Request-Id"));
        JsonNode details = details(rejected);
        assertThat(details.path("token_fingerprint").asText()).isEqualTo(fingerprint(UNKNOWN_TOKEN, 16));
        assertThat(details.path("reason").asText()).isEqualTo("unknown_session_token");
        assertThat(details.path("scope").asText()).isEqualTo("authentication");
        assertThat(textOf(rejected)).doesNotContain(UNKNOWN_TOKEN);

        // ещё два неизвестных токена с того же адреса внутри окна: строка одна, повторы считаются
        mockMvc.perform(get("/api/auth/me").with(remoteAddress(OFFICE)).header("Authorization", "Bearer 00000000-0000-0000-0000-00000000beef"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/auth/me").with(remoteAddress(OFFICE)).header("Authorization", "Bearer 00000000-0000-0000-0000-00000000cafe"))
                .andExpect(status().isUnauthorized());

        List<UserActivityEventEntity> window = awaitEvents(UserActivityType.LOGIN_FAILED, 2);
        UserActivityEventEntity repeats = window.stream().filter(event -> event.getCoalesceCount() > 1).findFirst().orElseThrow();
        assertThat(repeats.getAction()).isEqualTo("auth.session.rejected");
        assertThat(repeats.getErrorCode()).isEqualTo("unknown_session_token");
        assertThat(repeats.getCoalesceCount()).isEqualTo(2);
        assertThat(details(repeats).path("repeats").asBoolean()).isTrue();
        assertThat(details(repeats).path("requests_in_window").asInt()).isEqualTo(2);
        assertThat(window.stream().mapToInt(UserActivityEventEntity::getCoalesceCount).sum()).isEqualTo(3);
        assertThat(textOf(repeats)).doesNotContain("beef").doesNotContain("cafe");
    }

    // двадцать анонимных обращений к одному маршруту — одна строка, объединяющая все двадцать
    @Test
    void anonymousRequestsToARouteAreOneCoalescedEventWithTheCount() throws Exception {
        for (int poll = 0; poll < 20; poll++) {
            mockMvc.perform(get("/api/projects").with(remoteAddress(OFFICE)).header("User-Agent", USER_AGENT))
                    .andExpect(status().isUnauthorized());
        }

        UserActivityEventEntity anonymous = awaitEvent(UserActivityType.ACCESS_DENIED, "unauthenticated", 1);
        assertThat(anonymous.getUserId()).isEqualTo("anonymous");
        assertThat(anonymous.getAction()).isEqualTo("http.get");
        assertThat(anonymous.getErrorCode()).isEqualTo("unauthenticated");
        assertThat(anonymous.getErrorMessage()).isNull();
        assertThat(anonymous.getStatusCode()).isEqualTo(401);
        assertThat(anonymous.getHttpPath()).isEqualTo("/api/projects");
        assertThat(anonymous.getSessionId()).isNull();
        JsonNode details = details(anonymous);
        assertThat(details.path("resource").asText()).isEqualTo("/api/projects");
        assertThat(details.path("scope").asText()).isEqualTo("authentication");
        assertThat(anonymous.getCoalesceCount()).isEqualTo(1);

        List<UserActivityEventEntity> window = awaitEvents(UserActivityType.ACCESS_DENIED, 2);
        assertThat(window.stream().mapToInt(UserActivityEventEntity::getCoalesceCount).sum()).isEqualTo(20);
        assertThat(window).allSatisfy(event -> assertThat(event.getErrorCode()).isEqualTo("unauthenticated"));
        // запрос с предъявленным и отвергнутым токеном — другая строка, с другой причиной
        assertThat(window).noneSatisfy(event -> assertThat(event.getErrorCode()).isEqualTo("unknown_session_token"));
    }

    @Test
    void anonymousEventsOfDifferentRoutesAreSeparate() throws Exception {
        mockMvc.perform(get("/api/auth/me").with(remoteAddress(OFFICE))).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/projects").with(remoteAddress(OFFICE))).andExpect(status().isUnauthorized());

        List<UserActivityEventEntity> events = awaitEvents(UserActivityType.ACCESS_DENIED, 2);
        assertThat(events).extracting(UserActivityEventEntity::getHttpPath).containsExactlyInAnyOrder("/api/auth/me", "/api/projects");
    }

    @Test
    void apiKeyRequestsAreOneEventAWindowWithTheRealStatusAndTheCount() throws Exception {
        String plaintext = createApiKey("rejection-window");
        awaitEvents(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);

        MvcResult first = callWithApiKey(plaintext, OFFICE);
        int firstStatus = first.getResponse().getStatus();
        callWithApiKey(plaintext, OFFICE);

        UserActivityEventEntity used = awaitEvent(UserActivityType.API_KEY_USED, "api_key.authenticated", 1);
        assertThat(used.getUserId()).isEqualTo("system");
        assertThat(used.getAuthMethod()).isEqualTo("api_key");
        // код ответа — настоящий, тот же, что получил клиент
        assertThat(used.getStatusCode()).isEqualTo(firstStatus);
        assertThat(used.getCoalesceCount()).isEqualTo(1);
        assertThat(details(used).path("requests_in_window").asInt()).isEqualTo(1);
        assertThat(details(used).path("scope").asText()).isEqualTo("authentication");
        assertThat(textOf(used)).doesNotContain(plaintext);

        // второй адрес с тем же ключом — своя строка
        callWithApiKey(plaintext, "203.0.113.9");
        List<UserActivityEventEntity> events = awaitEvents(UserActivityType.API_KEY_USED, 3);
        assertThat(events.stream().filter(event -> "203.0.113.9".equals(event.getIp()))).hasSize(1);
        // повторы с первого адреса дописаны, когда окно закрылось
        assertThat(events.stream().filter(event -> OFFICE.equals(event.getIp()))
                .mapToInt(UserActivityEventEntity::getCoalesceCount).sum()).isEqualTo(2);
    }

    @Test
    void rejectedApiKeyIsJournaledWithFingerprintFormatAndCount() throws Exception {
        String presented = "hgd_" + "0123456789abcdef" + "unknown";
        String path = "/api/external/v1/runs/launch";

        mockMvc.perform(post(path).with(remoteAddress(OFFICE)).header("Authorization", "ApiKey " + presented))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(path).with(remoteAddress(OFFICE)).header("Authorization", "ApiKey " + presented))
                .andExpect(status().isUnauthorized());

        List<UserActivityEventEntity> window = awaitEvents(UserActivityType.API_KEY_USED, 2);
        UserActivityEventEntity rejected = window.stream().filter(event -> event.getCoalesceCount() == 1).findFirst().orElseThrow();
        assertThat(rejected.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(rejected.getUserId()).isEqualTo("anonymous");
        assertThat(rejected.getErrorCode()).isEqualTo("invalid_api_key");
        assertThat(rejected.getStatusCode()).isEqualTo(401);
        JsonNode details = details(rejected);
        assertThat(details.path("key_fingerprint").asText()).isEqualTo(fingerprint(presented, 12));
        assertThat(details.path("presented_format").asText()).isEqualTo("well_formed");
        assertThat(details.path("public_route").asBoolean(false)).isFalse();
        assertThat(details.path("scope").asText()).isEqualTo("authentication");
        assertThat(window.stream().mapToInt(UserActivityEventEntity::getCoalesceCount).sum()).isEqualTo(2);
        assertThat(window.toString()).doesNotContain("0123456789abcdef");
    }

    // ключ в схеме Bearer: одна строка — неудачная аутентификация ключом, а не ещё и «неизвестный токен»
    @Test
    void apiKeyInTheBearerSchemeIsOneWrongSchemeEvent() throws Exception {
        String plaintext = createApiKey("bearer-scheme");
        awaitEvents(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);

        mockMvc.perform(get("/api/external/v1/ping").with(remoteAddress(OFFICE)).header("Authorization", "Bearer " + plaintext))
                .andExpect(status().isUnauthorized());
        // барьер: очередь записи единая — когда записано событие позже пришедшего запроса, всё записанное
        // раньше уже в таблице, и «ровно одна строка» проверяется без гонки. Барьер ждётся по его собственному
        // адресу: строка о запросе с ключом (тот же тип была бы вторая) барьером стать не может
        mockMvc.perform(get("/api/auth/me").with(remoteAddress(BARRIER))
                        .header("Authorization", "Bearer " + UNKNOWN_TOKEN))
                .andExpect(status().isUnauthorized());
        awaitEventFrom(UserActivityType.LOGIN_FAILED, BARRIER);

        List<UserActivityEventEntity> keyEvents = eventsOf(UserActivityType.API_KEY_USED);
        assertThat(keyEvents).hasSize(1);
        UserActivityEventEntity wrongScheme = keyEvents.getFirst();
        assertThat(wrongScheme.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(details(wrongScheme).path("reason").asText()).isEqualTo("wrong_scheme");
        assertThat(details(wrongScheme).path("key_fingerprint").asText()).isEqualTo(fingerprint(plaintext, 12));
        assertThat(wrongScheme.getStatusCode()).isEqualTo(401);
        assertThat(textOf(wrongScheme)).doesNotContain(plaintext);
        // в типе неудачного входа — только событие барьера, с другого адреса: второй строки — «неизвестный токен
        // сессии» о том же запросе с ключом — нет, при любом порядке фильтров аутентификации в цепочке
        List<UserActivityEventEntity> rejectedLogins = eventsOf(UserActivityType.LOGIN_FAILED);
        assertThat(rejectedLogins).hasSize(1);
        assertThat(rejectedLogins.getFirst().getIp()).isEqualTo(BARRIER);
        assertThat(rejectedLogins.getFirst().getErrorCode()).isEqualTo("unknown_session_token");
    }

    // вход по токену провайдера в этом экземпляре выключен: носитель в форме такого токена предъявлен и отвергнут —
    // след остаётся, как у всякого предъявленного и непризнанного токена; ответ 401 прежний
    @Test
    void jwtShapedBearerIsJournaledWhileTheProviderLoginIsOff() throws Exception {
        String token = "eyJhbGciOiJSUzI1NiJ9." + "eyJzdWIiOiIxMjMifQ." + "signature-value";
        String address = "203.0.113.31";

        mockMvc.perform(get("/api/runs").with(remoteAddress(address)).header("Authorization", "Bearer " + token)
                        .header("User-Agent", USER_AGENT))
                .andExpect(status().isUnauthorized());

        UserActivityEventEntity rejected = awaitEventFrom(UserActivityType.LOGIN_FAILED, address);
        assertThat(rejected.getAction()).isEqualTo("auth.login");
        assertThat(rejected.getAuthMethod()).isEqualTo("oidc");
        assertThat(rejected.getUserId()).isEqualTo("anonymous");
        assertThat(rejected.getErrorCode()).isEqualTo("provider_login_disabled");
        assertThat(rejected.getErrorMessage()).isNull();
        assertThat(rejected.getStatusCode()).isEqualTo(401);
        JsonNode details = details(rejected);
        assertThat(details.path("reason").asText()).isEqualTo("provider_login_disabled");
        assertThat(details.path("token_fingerprint").asText()).isEqualTo(fingerprint(token, 16));
        assertThat(details.path("has_subject").asBoolean()).isTrue();
        assertThat(textOf(rejected)).doesNotContain("eyJzdWIiOiIxMjMifQ").doesNotContain("signature-value");
    }

    // вошедший по сессии на внешнем API: отказ назван отсутствующей ролью, а не «прочим отказом»
    @Test
    void sessionUserOnTheExternalApiIsDeniedByRole() throws Exception {
        String token = login("admin", "admin");

        mockMvc.perform(get("/api/external/v1/runs").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        UserActivityEventEntity denied = awaitEvent(UserActivityType.ACCESS_DENIED, "access_denied_role", 1);
        assertThat(denied.getUserId()).isEqualTo("admin");
        assertThat(denied.getStatusCode()).isEqualTo(403);
        assertThat(denied.getSessionId()).isEqualTo(sessionIdOf(token));
        JsonNode details = details(denied);
        assertThat(details.path("required_role").asText()).isEqualTo("API_KEY");
        assertThat(details.path("resource").asText()).isEqualTo("/api/external/v1/runs");
        assertThat(details.path("scope").asText()).isEqualTo("authorization");
    }

    // экран отклоняет до аутентификации: отказ без владельца — сессию по строке журнал не ищет; поток слит
    @Test
    void firewallRejectionsAreAnonymousAndMergedByAddressAndReason() throws Exception {
        String token = login("admin", "admin");
        for (int probe = 0; probe < 3; probe++) {
            mockMvc.perform(get("/api/admin/users").with(rawPath("/api/admin/users;x=" + probe)).with(remoteAddress(OFFICE))
                            .header("Authorization", "Bearer " + token).header("User-Agent", USER_AGENT))
                    .andExpect(status().isBadRequest());
        }

        List<UserActivityEventEntity> window = awaitEvents(UserActivityType.ACCESS_DENIED, 2);
        List<UserActivityEventEntity> rejections = window.stream()
                .filter(event -> "request_rejected".equals(event.getErrorCode())).toList();
        assertThat(rejections).hasSize(2);
        assertThat(rejections).allSatisfy(event -> {
            assertThat(event.getUserId()).isEqualTo("anonymous");
            assertThat(event.getStatusCode()).isEqualTo(400);
            assertThat(details(event).has("identified_after_rejection")).isFalse();
            assertThat(details(event).path("scope").asText()).isEqualTo("request_filter");
            assertThat(event.getSessionId()).isNull();
        });
        assertThat(rejections.stream().mapToInt(UserActivityEventEntity::getCoalesceCount).sum()).isEqualTo(3);
    }

    // идентификатор доверенного прокси хранится деталью и не подменяет идентификатор самого запроса
    @Test
    void upstreamRequestIdOfTheTrustedProxyIsStoredApartFromTheRequestId() throws Exception {
        MvcResult proxied = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Request-Id", "edge-7f3a-01")
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();

        UserActivityEventEntity login = awaitEvents(UserActivityType.LOGIN, 1).getFirst();
        assertThat(details(login).path("upstream_request_id").asText()).isEqualTo("edge-7f3a-01");
        assertThat(login.getRequestId()).isNotEqualTo("edge-7f3a-01").hasSize(36)
                .isEqualTo(proxied.getResponse().getHeader("X-Request-Id"));
        assertThat(login.getStatusCode()).isEqualTo(200);

        // от адреса вне списка доверенных заголовок игнорируется
        mockMvc.perform(get("/api/runs").with(remoteAddress("203.0.113.9")).header("X-Request-Id", "forged-edge-id"))
                .andExpect(status().isUnauthorized());

        UserActivityEventEntity anonymous = awaitEventFrom(UserActivityType.ACCESS_DENIED, "203.0.113.9");
        assertThat(anonymous.getErrorCode()).isEqualTo("unauthenticated");
        assertThat(details(anonymous).has("upstream_request_id")).isFalse();
        assertThat(textOf(anonymous)).doesNotContain("forged-edge-id");
    }

    // ---------- helpers ----------

    private JsonNode details(UserActivityEventEntity event) {
        try {
            return objectMapper.readTree(event.getDetailsJson());
        } catch (Exception unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    /** Все текстовые колонки события одной строкой — для проверки «чего в строке нет». */
    private static String textOf(UserActivityEventEntity event) {
        return String.join("\n", event.getUserId(), event.getUsernameSnapshot(), event.getEntityId(),
                event.getEntityTitleSnapshot(), event.getErrorMessage(), event.getDetailsJson(), event.getHttpPath(),
                event.getUserAgent(), event.getOnBehalfOf(), event.getAction(), event.getErrorCode());
    }

    /** Ожидаемый отпечаток — той же функцией, что считает журнал: отпечаток с ключом извне не пересчитать. */
    private static String fingerprint(String value, int hex) {
        return hex == 16
                ? ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint.token(value)
                : ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint.key(value);
    }

    private String sessionIdOf(String token) throws Exception {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", java.util.UUID.class,
                SessionTokenHasher.hash(token)).toString();
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String newUser(String teamRole) throws Exception {
        String adminToken = login("admin", "admin");
        String username = "rj" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Rejection Journal User");
        body.put("password", PASSWORD);
        body.put("team_role", teamRole);
        body.put("team_id", DEFAULT_TEAM_ID);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private String keyProject() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(id).name("API key " + id)
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        return id.toString();
    }

    private String createApiKey(String name) throws Exception {
        String adminToken = login("admin", "admin");
        MvcResult result = mockMvc.perform(post("/api/settings/api-keys")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(keyProject())))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("api_key").asText();
    }

    private MvcResult callWithApiKey(String plaintext, String remoteAddress) throws Exception {
        var request = get("/api/external/v1/ping").header("Authorization", "ApiKey " + plaintext);
        if (remoteAddress != null) {
            request = request.with(remoteAddress(remoteAddress));
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as("answer of the external API").isGreaterThanOrEqualTo(200);
        return result;
    }

    /** Запрос с путём ровно в том виде, в каком его прислал клиент. */
    private static RequestPostProcessor rawPath(String path) {
        return request -> {
            request.setRequestURI(path);
            return request;
        };
    }

    private static RequestPostProcessor remoteAddress(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity awaitEvent(UserActivityType type, String actionOrCode, int expected) throws InterruptedException {
        return awaitEvents(type, expected).stream()
                .filter(event -> actionOrCode.equals(event.getAction()) || actionOrCode.equals(event.getErrorCode()))
                .findFirst().orElseThrow();
    }

    /** Ждёт событие типа с адреса: запись асинхронна. */
    private UserActivityEventEntity awaitEventFrom(UserActivityType type, String address) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(type)) {
                if (address.equals(event.getIp())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " event from " + address);
        return null;
    }

    /** Ждёт, пока событий типа станет не меньше ожидаемого (журнал читается от нового к старому). */
    private List<UserActivityEventEntity> awaitEvents(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> events = eventsOf(type);
            if (events.size() >= expected) {
                return events;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getErrorCode()).toList());
        return null;
    }
}
