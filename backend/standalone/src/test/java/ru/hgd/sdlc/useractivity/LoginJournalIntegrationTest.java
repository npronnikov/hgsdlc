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
import org.springframework.context.ApplicationContext;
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
import ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.useractivity.service.IdentityFactsListener;

import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.AttemptedLogin;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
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
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * События входа и выхода на настоящем конвейере запроса: строка журнала проверяется по тому,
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
    private static final String VARIANT_PROBE = "variant-probe/1";
    private static final String PADDED_PROBE = "variant-probe/2";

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
    @Autowired
    private ApplicationContext context;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer coalescer;

    @BeforeEach
    void resetJournal() {
        // окна слияния отказов входа живут в памяти контекста: повтор из прошлого теста не должен
        // сливаться с первым событием этого
        coalescer.discard();
        context.getBean(IdentityFactsListener.class).forgetLoginRejections();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    // удачный вход и выход записывает перехватчик по итогу запроса: актёр входа — вошедшая учётная запись,
    // сессию оба события узнают по отпечатку токена; сам токен и пароль в журнал не попадают
    @Test
    void successfulPasswordLoginAndLogoutAreJournaledByTheInterceptor() throws Exception {
        String username = newUser(adminToken(), "DEV");
        String token = login(username, PASSWORD);
        awaitJournalIdle();

        UserActivityEventEntity loginEvent = await(UserActivityType.LOGIN, "auth.login", username);
        assertThat(loginEvent.getUserId()).isEqualTo(username);
        assertThat(loginEvent.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(loginEvent.getStatusCode()).isEqualTo(200);
        assertThat(loginEvent.getAuthMethod()).isEqualTo("session");
        assertThat(loginEvent.getEntityType()).isEqualTo("auth_session");
        assertThat(loginEvent.getSessionId()).isEqualTo(loginEvent.getEntityId()).hasSize(16).matches("[0-9a-f]{16}");
        assertThat(textOf(loginEvent)).doesNotContain(token).doesNotContain(PASSWORD);

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        awaitJournalIdle();

        UserActivityEventEntity logout = await(UserActivityType.LOGOUT, "auth.logout", username);
        assertThat(logout.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(logout.getStatusCode()).isEqualTo(204);
        // вход и выход одной сессии связаны: тот же отпечаток токена
        assertThat(logout.getEntityId()).isEqualTo(loginEvent.getEntityId());
        assertThat(textOf(logout)).doesNotContain(token);
        // чтение учётной записи, которое делает тест, и выход не оставляют лишних строк входа
        assertThat(eventsOf(UserActivityType.LOGIN).stream().filter(event -> username.equals(event.getUserId())))
                .hasSize(1);
        assertThat(eventsOf(UserActivityType.LOGIN_FAILED)).isEmpty();
    }

    /** Отказ входа по паролю — одна строка LOGIN_FAILED от службы входа; перехватчик её не дублирует. */
    @Test
    void rejectedPasswordLoginLeavesExactlyOneFailedLoginRow() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "wrong-" + UUID.randomUUID()))))
                .andExpect(status().isUnauthorized()).andReturn();
        awaitJournalIdle();

        List<UserActivityEventEntity> failed = eventsOf(UserActivityType.LOGIN_FAILED);
        assertThat(failed).hasSize(1);
        assertThat(failed.get(0).getUserId()).isEqualTo("admin");
        assertThat(failed.get(0).getErrorCode()).isEqualTo("wrong_password");
        assertThat(failed.get(0).getStatusCode()).isEqualTo(401);
        assertThat(textOf(failed.get(0))).doesNotContain("wrong-");
        assertThat(eventsOf(UserActivityType.LOGIN)).isEmpty();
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
        assertThat(blankPassword.getErrorMessage()).isNull();
        assertThat(details(blankPassword).path("attempted_username").asText()).isEqualTo("admin");

        // заполненный логин без учётной записи и пустой пароль: в поле логина, скорее всего, пароль —
        // от него в журнале нет ни первой буквы, ни точной длины, только диапазон длины
        rejectedLogin("{\"username\":\"bob\",\"password\":\"\"}");
        UserActivityEventEntity unknownLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 2);
        assertThat(unknownLogin.getUserId()).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(unknownLogin.getUsernameSnapshot()).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(details(unknownLogin).path("attempted_username").asText()).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(unknownLogin.getErrorMessage()).isNull();
        rejectedLogin("{\"username\":\"Hunter2!SuperSecret-CANARY\",\"password\":\"\"}");
        UserActivityEventEntity passwordLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 3);
        assertThat(passwordLogin.getUserId()).isEqualTo("[unrecognized login, 17-32 chars]");
        assertThat(textOf(passwordLogin)).doesNotContain("SuperSecret").doesNotContain("Hunter");

        // пустой логин: пароль из отклонённого тела в журнал не попадает
        rejectedLogin("{\"username\":\"   \",\"password\":\"canary-password-value\"}");
        UserActivityEventEntity blankLogin = awaitNewest(UserActivityType.LOGIN_FAILED, 4);
        assertThat(blankLogin.getUserId()).isEqualTo("anonymous");
        assertThat(blankLogin.getErrorMessage()).isNull();
        assertThat(details(blankLogin).path("attempted_username").asText()).isEmpty();

        // тело без полей: тот же анонимный отказ с того же адреса, что и пустой логин, — повтор в его окне,
        // новой строки сразу нет; закрытое окно дописывает повторы одним событием с их числом
        rejectedLogin("{}");
        coalescer.flush();
        UserActivityEventEntity empty = awaitNewest(UserActivityType.LOGIN_FAILED, 5);
        assertThat(empty.getErrorMessage()).isNull();
        assertThat(details(empty).path("repeats").asBoolean()).isTrue();
        assertThat(details(empty).path("requests_in_window").asInt()).isGreaterThan(0);

        // неразбираемое тело: логина нет — и пароля нет
        JsonNode broken = rejectedLogin("{\"username\":\"admin\",\"password\":");
        assertThat(broken.path("error").path("message").asText()).isEqualTo("Malformed request body or parameter");
        UserActivityEventEntity unreadable = awaitNewest(UserActivityType.LOGIN_FAILED, 6);
        assertThat(unreadable.getUserId()).isEqualTo("anonymous");
        assertThat(unreadable.getErrorMessage()).isNull();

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

    // введённый логин с переводом строки: попытка оставляет одну строку журнала действий, введённый логин
    // в ней — диапазоном длины, ни перевода строки, ни подделанной строки в журнале нет. Журнал приложения
    // служба входа пишет сама, введённый логин в неё приходит как есть — здесь проверяется только то,
    // что попытка видна одной записью и без пароля
    @Test
    void lineBreakInTypedLoginLeavesOneReducedRowInTheJournal() throws Exception {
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

            // учётной записи с таким именем нет, пароль факту отказа неизвестен: только диапазон длины
            String reduced = AttemptedLogin.journalForm(forged, null, false);
            assertThat(reduced).startsWith("[unrecognized login, ").doesNotContain("\n").doesNotContain("\r");
            UserActivityEventEntity rejected = awaitNewest(UserActivityType.LOGIN_FAILED, 1);
            assertThat(eventsOf(UserActivityType.LOGIN_FAILED)).hasSize(1);
            assertThat(rejected.getUserId()).isEqualTo(reduced);
            assertThat(rejected.getUsernameSnapshot()).isEqualTo(reduced);
            assertThat(details(rejected).path("attempted_username").asText()).isEqualTo(reduced);
            assertThat(details(rejected).path("reason").asText()).isEqualTo("user_not_found");
            assertThat(rejected.getErrorCode()).isEqualTo("user_not_found");
            assertThat(rejected.getErrorMessage()).isNull();
            // ни одна текстовая колонка строки не несёт ни перевода строки, ни подделанного текста
            assertThat(Stream.of(rejected.getUserId(), rejected.getUsernameSnapshot(), rejected.getEntityId(),
                    rejected.getEntityTitleSnapshot(), rejected.getErrorMessage(), rejected.getDetailsJson(),
                    rejected.getHttpPath(), rejected.getUserAgent(), rejected.getOnBehalfOf(), rejected.getAction(),
                    rejected.getErrorCode()).map(String::valueOf)).allSatisfy(column -> assertThat(column).doesNotContain("\n")
                    .doesNotContain("\r").doesNotContain("nobody").doesNotContain("FORGED7Q")
                    .doesNotContain("2026-12-13"));

            // попытка видна в журнале приложения одной записью, и ни одна запись не называет пароль
            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).filteredOn(message -> message.contains("Login failed")).hasSize(1);
            assertThat(messages).allSatisfy(message -> assertThat(message).doesNotContain("wrong"));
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
        // сессия события — отпечаток выданного токена, а не чужой токен, который принёс запрос
        assertThat(login.getSessionId()).isEqualTo(CredentialFingerprint.token(token));
        assertThat(login.getSessionId()).isNotEqualTo(CredentialFingerprint.token(adminToken));
        assertThat(login.getAuthMethod()).isEqualTo("session");
        assertThat(login.getUserId()).isEqualTo(username);

        // неудачный вход сессии не выдаёт: в его событии нет ни чужой сессии, ни чужого имени
        String attempted = "missing-" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/auth/login").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", attempted, "password", "wrong"))))
                .andExpect(status().isUnauthorized());
        // логина без учётной записи в журнале нет целиком: только диапазон длины — ни первой буквы,
        // ни точной длины
        String reduced = AttemptedLogin.journalForm(attempted, null, false);
        assertThat(reduced).isEqualTo("[unrecognized login, 9-16 chars]");
        UserActivityEventEntity rejected = await(UserActivityType.LOGIN_FAILED, "auth.login", reduced);
        assertThat(rejected.getUserId()).isEqualTo(reduced);
        assertThat(rejected.getUsernameSnapshot()).isEqualTo(reduced);
        assertThat(details(rejected).path("attempted_username").asText()).isEqualTo(reduced);
        assertThat(details(rejected).path("reason").asText()).isEqualTo("user_not_found");
        assertThat(rejected.getErrorCode()).isEqualTo("user_not_found");
        assertThat(textOf(rejected)).doesNotContain("missing-");
        assertThat(rejected.getSessionId()).isNull();
        assertThat(rejected.getAuthMethod()).isEqualTo("session");

        // вход, отклонённый до службы, — тот же случай
        mockMvc.perform(post("/api/auth/login").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", ""))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity invalid = await(UserActivityType.LOGIN_FAILED, "auth.login", "admin");
        // отображаемое имя учётной записи журнал больше не дочитывает: снимок имени — сам логин
        assertThat(invalid.getUsernameSnapshot()).isEqualTo("admin");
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
        // учётной записи с таким логином нет, а факту отказа пароль неизвестен — хранится диапазон длины
        assertThat(rejected.getUserId()).isEqualTo("[unrecognized login, 5-8 chars]");
        assertThat(rejected.getUsernameSnapshot()).isEqualTo("[unrecognized login, 5-8 chars]");
        assertThat(details(rejected).path("attempted_username").asText()).isEqualTo("[unrecognized login, 5-8 chars]");
        // настоящая причина отказа — в событии, а клиенту по-прежнему общий ответ
        assertThat(details(rejected).path("reason").asText()).isEqualTo("user_not_found");

        // вход, отклонённый до службы: логин из тела, которое связывание успело собрать
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "bo\ndy", "password", ""))))
                .andExpect(status().isBadRequest());
        UserActivityEventEntity invalid = awaitNewest(UserActivityType.LOGIN_FAILED, 2);
        assertThat(invalid.getUserId()).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(invalid.getUsernameSnapshot()).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(details(invalid).path("attempted_username").asText()).isEqualTo("[unrecognized login, 1-4 chars]");
    }

    // пароль в поле логина: от текста без учётной записи журнал хранит только диапазон длины — каким бы ни было
    // поле пароля (другое значение, то же значение, пустое), где бы запрос ни отклонили (служба входа или
    // проверка тела); каждая попытка — одна строка
    @Test
    void passwordTypedIntoTheLoginFieldIsNotStored() throws Exception {
        String secret = "Hunter2!SuperSecret-CANARY";
        String sameSecret = "Zx9!Quoth-The-Raven-Nevermore-CANARY-2";
        String secretForm = AttemptedLogin.journalForm(secret, null, false);
        String sameSecretForm = AttemptedLogin.journalForm(sameSecret, null, false);
        // разные диапазоны длины: попытки не сливаются в одно окно повторов
        assertThat(secretForm).isEqualTo("[unrecognized login, 17-32 chars]");
        assertThat(sameSecretForm).isEqualTo("[unrecognized login, 33+ chars]");

        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", secret, "password", "x"))))
                .andExpect(status().isUnauthorized());
        // логин совпал с паролем: в поле логина точно пароль
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", sameSecret, "password", sameSecret))))
                .andExpect(status().isUnauthorized());
        // отклонённый до службы: пустой пароль
        rejectedLogin(objectMapper.writeValueAsString(Map.of("username", secret, "password", "")));
        // учётная запись с таким логином есть: попытка видна по имени счёта
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "wrong"))))
                .andExpect(status().isUnauthorized());
        rejectedLogin(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "")));

        // все пять событий ждут хранилища в очереди писателя — они асинхронны
        awaitNewest(UserActivityType.LOGIN_FAILED, 5);
        List<UserActivityEventEntity> attempts = eventsOf(UserActivityType.LOGIN_FAILED);
        assertThat(attempts).hasSize(5);
        // только диапазон длины: ни первой буквы, ни точной длины, ни отметки о совпадении с паролем
        assertThat(attempts.stream().map(UserActivityEventEntity::getUserId).toList()).containsExactlyInAnyOrder(
                secretForm, sameSecretForm, secretForm, "admin", "admin");
        // снимок имени — сам логин: отображаемое имя учётной записи журнал больше не дочитывает
        assertThat(attempts.stream().map(UserActivityEventEntity::getUsernameSnapshot).toList())
                .containsExactlyInAnyOrder(secretForm, sameSecretForm, secretForm, "admin", "admin");
        assertThat(attempts.stream().map(this::attemptedUsername).toList())
                .containsExactlyInAnyOrder(secretForm, sameSecretForm, secretForm, "admin", "admin");
        assertThat(attempts).allSatisfy(attempt -> {
            assertThat(attempt.getAction()).isEqualTo("auth.login");
            assertThat(attempt.getResult()).isEqualTo(ActivityResult.DENIED);
            assertThat(attempt.getErrorMessage()).isNull();
        });
        // ни в одной текстовой колонке события — ни пароля, ни его обрывка
        assertThat(attempts).allSatisfy(event -> assertThat(textOf(event))
                .doesNotContain("SuperSecret").doesNotContain("Hunter").doesNotContain("CANARY")
                .doesNotContain("Nevermore").doesNotContain("Quoth"));
        assertThat(eventsOf(UserActivityType.LOGIN)).isEmpty();
    }

    // выход отвечает 204; событие выходу известно
    @Test
    void logoutCarriesItsResponseCode() throws Exception {
        String token = login(newUser(adminToken(), "DEV"), PASSWORD);

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        UserActivityEventEntity logout = await(UserActivityType.LOGOUT, "auth.logout");
        assertThat(logout.getStatusCode()).isEqualTo(204);
        assertThat(details(logout).path("scope").asText()).isEqualTo("session");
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

    /**
     * Ждёт, пока писатель не запишет всё предложенное: очередь пуста ещё в тот момент, когда он несёт
     * последний батч, — спокойствие нужно подряд.
     */
    private void awaitJournalIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            calm = writer.pendingCount() == 0 ? calm + 1 : 0;
        }
        assertThat(writer.pendingCount()).as("the writer queue is drained").isZero();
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

    /** Ждёт событие типа с таким агентом клиента: запрос помечен агентом, и его событие узнаётся среди прочих. */
    private UserActivityEventEntity awaitByUserAgent(UserActivityType type, String userAgent) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(type)) {
                if (userAgent.equals(event.getUserAgent())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " event of agent " + userAgent + " within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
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
