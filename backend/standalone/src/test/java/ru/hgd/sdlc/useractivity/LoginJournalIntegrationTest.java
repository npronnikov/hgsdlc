package ru.hgd.sdlc.useractivity;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.slf4j.LoggerFactory;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * События входа и сессии на настоящем конвейере запроса: строка журнала проверяется по тому,
 * что ушло в запросе и что получил клиент.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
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
    private AuthService authService;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void expiredSessionIsJournaledWithItsReason() throws Exception {
        String adminToken = adminToken();
        String username = newUser(adminToken, "DEV");
        String token = login(username, PASSWORD);
        jdbcTemplate.update("UPDATE sessions SET expires_at = ? WHERE token_hash = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), SessionTokenHasher.hash(token));

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());

        UserActivityEventEntity expired = await(UserActivityType.SESSION_EXPIRED, "auth.session.expired");
        assertThat(expired.getUserId()).isEqualTo(username);
        // рядом с кодом — текст причины, как у остальных отказов входа
        assertThat(expired.getErrorCode()).isEqualTo("session_expired");
        assertThat(expired.getErrorMessage()).isEqualTo("Session expired");
        assertThat(expired.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(expired.getSessionId()).isEqualTo(expired.getEntityId());
    }

    @Test
    void unauthorizedAnswerCarriesTheRequestIdOfTheExpiryEvent() throws Exception {
        String token = login(newUser(adminToken(), "DEV"), PASSWORD);
        jdbcTemplate.update("UPDATE sessions SET expires_at = ? WHERE token_hash = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), SessionTokenHasher.hash(token));

        MvcResult expired = mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized()).andReturn();
        MvcResult anonymous = mockMvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized()).andReturn();

        // ответ 401 пишется в security-цепочке: идентификатор запроса клиент получает и здесь
        assertThat(expired.getResponse().getHeader("X-Request-Id"))
                .isEqualTo(await(UserActivityType.SESSION_EXPIRED, "auth.session.expired").getRequestId());
        assertThat(anonymous.getResponse().getHeader("X-Request-Id")).isNotBlank();
    }

    @Test
    void expiryOfASessionNobodyReturnsToIsJournaledByTheSweep() throws Exception {
        String token = login(newUser(adminToken(), "DEV"), PASSWORD);
        UUID sessionId = sessionIdOf(token);
        Instant expiredAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        expire(token, expiredAt);

        // до проверки событие появляется только от запроса с таким токеном
        assertThat(reportedAt(sessionId)).isNull();
        authService.reportExpiredSessions();

        UserActivityEventEntity swept = awaitSessionEvent(sessionId);
        assertThat(swept.getAction()).isEqualTo("auth.session.expired");
        assertThat(swept.getErrorCode()).isEqualTo("session_expired");
        assertThat(swept.getSessionId()).isEqualTo(sessionId.toString());
        // в событии — настоящий момент истечения и то, что его записала проверка, а не запрос
        assertThat(details(swept).path("expired_at").asText()).isEqualTo(expiredAt.toString());
        assertThat(details(swept).path("reported_by").asText()).isEqualTo("sweep");
        assertThat(reportedAt(sessionId)).isNotNull();

        // одна сессия — одно событие: повторная проверка и запрос с тем же токеном молчат
        authService.reportExpiredSessions();
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        Thread.sleep(300);
        assertThat(eventsOf(UserActivityType.SESSION_EXPIRED).stream()
                .filter(event -> sessionId.toString().equals(event.getSessionId()))).hasSize(1);
    }

    @Test
    void requestWithAnExpiredTokenJournalsTheExpiryFirstAndTheSweepDoesNotRepeatIt() throws Exception {
        String adminToken = adminToken();
        String used = login(newUser(adminToken, "DEV"), PASSWORD);
        String silent = login(newUser(adminToken, "DEV"), PASSWORD);
        UUID usedId = sessionIdOf(used);
        UUID silentId = sessionIdOf(silent);
        expire(used, Instant.now().minusSeconds(60));
        expire(silent, Instant.now().minusSeconds(60));

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + used))
                .andExpect(status().isUnauthorized());
        UserActivityEventEntity byRequest = awaitSessionEvent(usedId);
        assertThat(details(byRequest).path("reported_by").asText()).isEqualTo("request");
        assertThat(reportedAt(silentId)).isNull();

        // проверка дописывает только ту сессию, с которой никто не пришёл, — и тоже один раз
        authService.reportExpiredSessions();
        UserActivityEventEntity swept = awaitSessionEvent(silentId);
        assertThat(details(swept).path("reported_by").asText()).isEqualTo("sweep");
        authService.reportExpiredSessions();
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + used))
                .andExpect(status().isUnauthorized());
        Thread.sleep(300);
        for (UUID session : List.of(usedId, silentId)) {
            assertThat(eventsOf(UserActivityType.SESSION_EXPIRED).stream()
                    .filter(event -> session.toString().equals(event.getSessionId()))).hasSize(1);
        }
    }

    private void expire(String token, Instant expiresAt) {
        jdbcTemplate.update("UPDATE sessions SET expires_at = ? WHERE token_hash = ?", Timestamp.from(expiresAt), SessionTokenHasher.hash(token));
    }

    private Timestamp reportedAt(UUID sessionId) {
        return jdbcTemplate.queryForObject("SELECT expired_reported_at FROM sessions WHERE id = ?", Timestamp.class,
                sessionId);
    }

    private UserActivityEventEntity awaitSessionEvent(UUID sessionId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.SESSION_EXPIRED)) {
                if (sessionId.toString().equals(event.getSessionId())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no SESSION_EXPIRED event of session " + sessionId + " within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(UserActivityType.SESSION_EXPIRED).stream().map(UserActivityEventEntity::getSessionId).toList());
        return null;
    }

    @Test
    void loginRejectedBeforeTheServiceIsJournaledAsAFailedLogin() throws Exception {
        // пустой пароль при заполненном логине
        JsonNode rejected = rejectedLogin("{\"username\":\"admin\",\"password\":\"\"}");
        // ответ клиенту строит общий обработчик ошибок, как и прежде
        assertThat(rejected.path("error").path("code").asText()).isEqualTo("validation_error");
        assertThat(rejected.path("error").path("message").asText()).isEqualTo("Validation failed");
        assertThat(rejected.path("error").path("details").fieldNames()).toIterable().containsExactly("password");
        UserActivityEventEntity blankPassword = awaitNewest(UserActivityType.LOGIN_FAILED, 1);
        // логин называет учётную запись — хранится как есть
        assertThat(blankPassword.getUserId()).isEqualTo("admin");
        assertThat(blankPassword.getErrorMessage()).isEqualTo("Validation failed: password");
        assertThat(details(blankPassword).path("attempted_username").asText()).isEqualTo("admin");

        // заполненный логин без учётной записи: в поле логина мог оказаться пароль
        rejectedLogin("{\"username\":\"bob\",\"password\":\"\"}");
        UserActivityEventEntity unknownLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 2);
        assertThat(unknownLogin.getUserId()).isEqualTo("b•••• (3)");
        assertThat(unknownLogin.getErrorMessage()).isEqualTo("Validation failed: password");
        rejectedLogin("{\"username\":\"Hunter2!SuperSecret-CANARY\",\"password\":\"\"}");
        UserActivityEventEntity passwordLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 3);
        assertThat(passwordLogin.getUserId()).isEqualTo("H•••• (26)");
        assertThat(textOf(passwordLogin)).doesNotContain("SuperSecret").doesNotContain("Hunter");

        // пустой логин: пароль из отклонённого тела в журнал не попадает
        rejectedLogin("{\"username\":\"   \",\"password\":\"canary-password-value\"}");
        UserActivityEventEntity blankLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 4);
        assertThat(blankLogin.getUserId()).isEqualTo("anonymous");
        assertThat(blankLogin.getErrorMessage()).isEqualTo("Validation failed: username");
        assertThat(details(blankLogin).path("attempted_username").asText()).isEmpty();

        // тело без полей
        rejectedLogin("{}");
        UserActivityEventEntity empty = awaitNewest(UserActivityType.LOGIN_FAILED, 5);
        assertThat(empty.getErrorMessage()).startsWith("Validation failed").contains("username").contains("password");

        // неразбираемое тело: логина нет — и пароля нет
        JsonNode broken = rejectedLogin("{\"username\":\"admin\",\"password\":");
        assertThat(broken.path("error").path("message").asText()).isEqualTo("Malformed request body or parameter");
        UserActivityEventEntity unreadable = awaitNewest(UserActivityType.LOGIN_FAILED, 6);
        assertThat(unreadable.getUserId()).isEqualTo("anonymous");
        assertThat(unreadable.getErrorMessage()).isEqualTo("Malformed request body or parameter");

        List<UserActivityEventEntity> attempts = eventsOf(UserActivityType.LOGIN_FAILED);
        assertThat(attempts).hasSize(6).allSatisfy(attempt -> {
            assertThat(attempt.getAction()).isEqualTo("auth.login");
            assertThat(attempt.getResult()).isEqualTo(ActivityResult.DENIED);
            assertThat(attempt.getStatusCode()).isEqualTo(400);
            assertThat(attempt.getAuthMethod()).isEqualTo("session");
            assertThat(attempt.getErrorCode()).isEqualTo("validation_error");
        });
        assertThat(attempts).allSatisfy(attempt -> assertThat(textOf(attempt)).doesNotContain("canary-password-value"));
        // событие то же, что у неверного пароля: того же типа, ни одна попытка не вошла
        assertThat(eventsOf(UserActivityType.LOGIN)).isEmpty();
    }

    @Test
    void lineBreakInTypedLoginDoesNotForgeApplicationLogLines() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(AuthService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String forged = "nobody\n2026-12-13 22:30:00.000 ERROR 1 --- [main] r.h.sdlc.AuthController"
                    + " : FORGED7Q : admin session opened";
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("username", forged, "password", "wrong"))))
                    .andExpect(status().isUnauthorized());

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            // попытка видна в журнале приложения — только одной строкой и сокращённым логином:
            // учётной записи с таким именем нет, значит текст мог быть паролем
            String reduced = AttemptedLogin.journalForm(forged, "wrong", false);
            assertThat(reduced).startsWith("n•••• (");
            assertThat(messages).anySatisfy(message -> assertThat(message).contains("Login failed").contains(reduced));
            assertThat(messages).allSatisfy(message -> assertThat(message).doesNotContain("\n").doesNotContain("\r")
                    .doesNotContain("nobody").doesNotContain("FORGED7Q").doesNotContain("2026-12-13"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void loginBearingAnotherUsersValidTokenRefersOnlyToTheSessionItIssued() throws Exception {
        String adminToken = adminToken();
        UUID foreignSession = sessionIdOf(adminToken);
        String username = newUser(adminToken, "DEV");

        // запрос входа принёс чужой действующий токен — так бывает, когда интерфейс приписывает его к каждому запросу
        String token = loginWith(adminToken, username, PASSWORD);
        UserActivityEventEntity login = await(UserActivityType.LOGIN, "auth.login", username);
        assertThat(login.getSessionId()).isEqualTo(sessionIdOf(token).toString());
        assertThat(login.getSessionId()).isNotEqualTo(foreignSession.toString());
        assertThat(login.getAuthMethod()).isEqualTo("session");
        assertThat(login.getUsernameSnapshot()).isEqualTo("Login Journal User");

        // неудачный вход сессии не выдаёт: в его событии нет ни чужой сессии, ни чужого имени
        String attempted = "missing-" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/auth/login").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", attempted, "password", "wrong"))))
                .andExpect(status().isUnauthorized());
        // логина без учётной записи в журнале нет целиком: только первая буква и длина
        String reduced = AttemptedLogin.journalForm(attempted, "wrong", false);
        UserActivityEventEntity rejected = await(UserActivityType.LOGIN_FAILED, "auth.login", reduced);
        assertThat(rejected.getUserId()).isEqualTo("m•••• (16)");
        assertThat(rejected.getUsernameSnapshot()).isEqualTo("m•••• (16)");
        assertThat(rejected.getSessionId()).isNull();
        assertThat(rejected.getAuthMethod()).isEqualTo("session");

        // вход, отклонённый до службы, — тот же случай
        mockMvc.perform(post("/api/auth/login").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", ""))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity invalid = await(UserActivityType.LOGIN_FAILED, "auth.login", "admin");
        assertThat(invalid.getUsernameSnapshot()).isEqualTo("Admin");
        assertThat(invalid.getSessionId()).isNull();
    }

    @Test
    void lineBreakInTypedLoginIsNotStoredInTheJournal() throws Exception {
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", "no\nbody\r\u0007", "password", "wrong"))))
                .andExpect(status().isUnauthorized());
        UserActivityEventEntity rejected = awaitNewest(UserActivityType.LOGIN_FAILED, 1);
        // введённый логин — одна строка: перевод строки не вставляет в журнал свою строку;
        // учётной записи с таким логином нет — хранится первая буква и длина
        assertThat(rejected.getUserId()).isEqualTo("n•••• (6)");
        assertThat(rejected.getUsernameSnapshot()).isEqualTo("n•••• (6)");
        assertThat(details(rejected).path("attempted_username").asText()).isEqualTo("n•••• (6)");

        // вход, отклонённый до службы: логин из тела, которое связывание успело собрать
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "bo\ndy", "password", ""))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity invalid = awaitNewest(UserActivityType.LOGIN_FAILED, 2);
        assertThat(invalid.getUserId()).isEqualTo("b•••• (4)");
        assertThat(invalid.getUsernameSnapshot()).isEqualTo("b•••• (4)");
        assertThat(details(invalid).path("attempted_username").asText()).isEqualTo("b•••• (4)");
    }

    @Test
    void passwordTypedIntoTheLoginFieldIsNotStored() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(AuthService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String secret = "Hunter2!SuperSecret-CANARY";
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("username", secret, "password", "x"))))
                    .andExpect(status().isUnauthorized());
            // логин совпал с паролем: в поле логина точно пароль
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("username", secret, "password", secret))))
                    .andExpect(status().isUnauthorized());
            // отклонённый до службы: пустой пароль
            rejectedLogin(objectMapper.writeValueAsString(Map.of("username", secret, "password", "")));
            // учётная запись с таким логином есть: попытка видна по имени счёта
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "wrong"))))
                    .andExpect(status().isUnauthorized());
            rejectedLogin(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "")));

            List<UserActivityEventEntity> attempts = eventsOf(UserActivityType.LOGIN_FAILED);
            assertThat(attempts).hasSize(5);
            assertThat(attempts.stream().map(UserActivityEventEntity::getUserId).toList()).containsExactlyInAnyOrder(
                    "H•••• (26)", AttemptedLogin.PASSWORD_MARKER, "H•••• (26)", "admin", "admin");
            // снимок имени учётной записи — её отображаемое имя; у сокращённого логина его взять неоткуда
            assertThat(attempts.stream().map(UserActivityEventEntity::getUsernameSnapshot).toList())
                    .containsExactlyInAnyOrder("H•••• (26)", AttemptedLogin.PASSWORD_MARKER, "H•••• (26)", "Admin", "Admin");
            assertThat(attempts.stream().map(this::attemptedUsername).toList())
                    .containsExactlyInAnyOrder("H•••• (26)", AttemptedLogin.PASSWORD_MARKER, "H•••• (26)", "admin", "admin");
            // ни в одной текстовой колонке события — ни пароля, ни его обрывка
            assertThat(attempts).allSatisfy(event -> assertThat(textOf(event))
                    .doesNotContain("SuperSecret").doesNotContain("Hunter").doesNotContain("CANARY"));
            // журнал приложения говорит о попытке тем же сокращённым логином
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList())
                    .anySatisfy(message -> assertThat(message).contains("user not found for username=H•••• (26)"))
                    .allSatisfy(message -> assertThat(message).doesNotContain("SuperSecret").doesNotContain("Hunter"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    /** Все текстовые колонки события одной строкой — для проверки «чего в строке нет». */
    private static String textOf(UserActivityEventEntity event) {
        return String.join("\n", event.getUserId(), event.getUsernameSnapshot(), event.getEntityId(),
                event.getEntityTitleSnapshot(), event.getErrorMessage(), event.getDetailsJson(), event.getHttpPath(),
                event.getUserAgent(), event.getOnBehalfOf(), event.getAction(), event.getErrorCode());
    }

    private String attemptedUsername(UserActivityEventEntity event) {
        try {
            return details(event).path("attempted_username").asText();
        } catch (Exception unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    // ---------- helpers ----------

    private UUID sessionIdOf(String token) {
        return jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE token_hash = ?", UUID.class, SessionTokenHasher.hash(token));
    }

    private String loginWith(String bearerToken, String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(json(post("/api/auth/login"), bearerToken)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private String adminToken() throws Exception {
        return login("admin", "admin");
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String newUser(String adminToken, String teamRole) throws Exception {
        String username = "lj" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Login Journal User");
        body.put("password", PASSWORD);
        body.put("team_role", teamRole);
        body.put("team_id", DEFAULT_TEAM_ID);
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return objectMapper.readTree(event.getDetailsJson());
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Самое свежее событие типа с таким действием: журнал читается от нового к старому. */
    private JsonNode rejectedLogin(String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** Ждёт n-е событие типа и возвращает самое свежее из них. */
    private UserActivityEventEntity awaitNewest(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).size() >= expected) {
                return eventsOf(type).get(0);
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getErrorMessage()).toList());
        return null;
    }

    private UserActivityEventEntity await(UserActivityType type, String action, String userId)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(type)) {
                if (action.equals(event.getAction()) && userId.equals(event.getUserId())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " event of " + userId + " within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
        return null;
    }

    private UserActivityEventEntity await(UserActivityType type, String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(type)) {
                if (action.equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
        return null;
    }
}
