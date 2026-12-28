package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityEventFactoryTest {

    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new ObjectMapper());

    private static UserActivityEventEntity create(ActivityDetailsSanitizer sanitizer, UserActivityRecord record) {
        return UserActivityEventFactory.create(record, null, sanitizer, Instant.EPOCH, "node-1");
    }

    /** Текст ошибки доступа к данным приходит из Spring вместе с командой SQL: в журнал он идёт без оператора. */
    @Test
    void errorMessageIsNeverStoredWhateverTheCapturePointBrought() {
        // текст отказа базы с оператором, текст прочего отказа: событие несёт только код
        String jdbc = "PreparedStatementCallback; SQL [select uaee1_0_.id from audit.user_activity_events e0_ "
                + "where e0_.action = 'x[1]']; ERROR: relation \"audit.user_activity_events\" does not exist";
        assertThat(create(sanitizer, failed(jdbc)).getErrorMessage()).isNull();
        assertThat(create(sanitizer, failed("line one\nline two")).getErrorMessage()).isNull();
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .result(ActivityResult.FAILURE).errorCode("internal_error").errorMessage("boom").build()))
                .satisfies(event -> {
                    assertThat(event.getErrorMessage()).isNull();
                    assertThat(event.getErrorCode()).isEqualTo("internal_error");
                });
    }

    /** Знаки, которых база не хранит, не доходят до события: один такой знак отвергал бы весь батч записи. */
    @Test
    void signsTheDatabaseDoesNotKeepAreRemovedFromTheEvent() {
        UserActivityEventEntity event = create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                .userId("alice").displayName("Al\u0000ice").entityType("project").entityId("p\u00001")
                .entityTitle("Проект \uD83D\uDE00\u0000").action("projects.\u0000update")
                .result(ActivityResult.FAILURE).errorCode("E\u00001").errorMessage("ошибка \u0000 в тексте")
                .details(Map.of("note", "a\u0000b")).build());

        assertThat(event.getUserId()).isEqualTo("alice");
        assertThat(event.getUsernameSnapshot()).isEqualTo("Alice");
        assertThat(event.getEntityId()).isEqualTo("p1");
        assertThat(event.getEntityTitleSnapshot()).isEqualTo("Проект \uD83D\uDE00");
        assertThat(event.getAction()).isEqualTo("projects.update");
        assertThat(event.getErrorCode()).isEqualTo("E1");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetailsJson()).isEqualTo("{\"note\":\"ab\"}");
    }

    private static UserActivityRecord failed(String message) {
        return UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .result(ActivityResult.FAILURE).errorMessage(message).build();
    }

    @Test
    void identifierFromAPathVariableIsMaskedBeforeItIsCut() {
        String jwt = "eyJ" + "b".repeat(150) + ".eyJsubIn0.signature";

        UserActivityEventEntity token = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION).userId("alice").entityType("project")
                .entityId("ghp_" + "a".repeat(36) + "-opaque-tail").build());
        UserActivityEventEntity truncated = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION).userId("alice").entityType("scm_provider").entityId(jwt).build());

        assertThat(token.getEntityId()).isEqualTo("[REDACTED:github_token]-opaque-tail");
        // усечение до 128 знаков оставляло начало JWT, которое уже не узнать по форме
        assertThat(truncated.getEntityId()).isEqualTo("[REDACTED:jwt]");
        // обычные идентификаторы не меняются
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .entityType("project").entityId("11111111-1111-1111-1111-111111111111").build()).getEntityId())
                .isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    @Test
    void executorKeepsItsKindAndMasksTheRest() {
        assertThat(create(sanitizer, record("api_key:ci-window pw=hunter2 tok=opaquevalue")).getOnBehalfOf())
                .isEqualTo("api_key:ci-window [redacted] [redacted]");
        assertThat(create(sanitizer, record("api_key:gitlab-ci")).getOnBehalfOf()).isEqualTo("api_key:gitlab-ci");
        assertThat(create(sanitizer, record("agent:claude")).getOnBehalfOf()).isEqualTo("agent:claude");
        assertThat(create(sanitizer, record("system")).getOnBehalfOf()).isEqualTo("system");
        assertThat(create(sanitizer, record(null)).getOnBehalfOf()).isNull();
    }

    @Test
    void sessionOfLoginEventsIsStillTheSessionIdentifier() {
        UserActivityEventEntity login = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).userId("alice").entityType("auth_session")
                .entityId("11111111-1111-1111-1111-111111111111").build());

        assertThat(login.getEntityId()).isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(login.getSessionId()).isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(login.getAuthMethod()).isEqualTo("session");
    }

    @Test
    void loginEventRefersToTheSessionTheLoginIssuedNotToTheOneTheRequestCameWith() {
        // запрос входа принёс чужой действующий токен
        ActivityRequestContext foreign = new ActivityRequestContext("203.0.113.42", "UA/1", "POST",
                "/api/auth/login", "req-1", 200, "session-of-another-user", "session");

        UserActivityEventEntity login = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).userId("alice").entityType("auth_session")
                .entityId("11111111-1111-1111-1111-111111111111").build(), foreign, sanitizer, Instant.EPOCH, "node-1");
        UserActivityEventEntity failed = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("alice").build(), foreign, sanitizer, Instant.EPOCH, "node-1");

        assertThat(login.getSessionId()).isEqualTo("11111111-1111-1111-1111-111111111111");
        // неудачный вход сессии не выдаёт — чужая сессия его не заменит
        assertThat(failed.getSessionId()).isNull();
        assertThat(failed.getAuthMethod()).isEqualTo("session");
    }

    @Test
    void loginBroughtByAnApiKeyIsStillAPasswordLogin() {
        ActivityRequestContext apiKey = new ActivityRequestContext("203.0.113.42", "UA/1", "POST",
                "/api/auth/login", "req-1", 200, "key-of-a-ci-job", "api_key");

        UserActivityEventEntity login = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).userId("alice").entityType("auth_session")
                .entityId("11111111-1111-1111-1111-111111111111").build(), apiKey, sanitizer, Instant.EPOCH, "node-1");

        assertThat(login.getSessionId()).isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(login.getAuthMethod()).isEqualTo("session");
    }

    @Test
    void typedLoginIsWrittenOnASingleLine() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("attempted_username", "no\u2028body\u001f");
        details.put("reason", "invalid_credentials");
        UserActivityEventEntity failed = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("no\nbody\r\u0007").details(details).build());

        assertThat(failed.getUserId()).isEqualTo("nobody");
        assertThat(failed.getUsernameSnapshot()).isEqualTo("nobody");
        // остальные детали — на своих местах, область события — первой
        assertThat(failed.getDetailsJson()).isEqualTo(
                "{\"scope\":\"authentication\",\"attempted_username\":\"nobody\",\"reason\":\"invalid_credentials\"}");
    }

    @Test
    void loginMadeOnlyOfControlSignsIsAnonymous() {
        UserActivityEventEntity failed = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("\u0000\u001f")
                .details(Map.of("attempted_username", "")).build());

        assertThat(failed.getUserId()).isEqualTo("anonymous");
        assertThat(failed.getDetailsJson()).isEqualTo("{\"scope\":\"authentication\",\"attempted_username\":\"\"}");
    }

    // у каждого (тип, действие) группы входа и доступа область записана явно: новый случай нельзя забыть
    @Test
    void everyEventOfTheAuthGroupCarriesItsExplicitScope() {
        Map<AuthActivity.Event, String> expected = Map.of(
                new AuthActivity.Event(UserActivityType.LOGIN, AuthActivity.LOGIN), "authentication",
                new AuthActivity.Event(UserActivityType.LOGIN_FAILED, AuthActivity.LOGIN), "authentication",
                new AuthActivity.Event(UserActivityType.LOGIN_FAILED, AuthActivity.SESSION_REJECTED), "authentication",
                new AuthActivity.Event(UserActivityType.LOGOUT, AuthActivity.LOGOUT), "session",
                new AuthActivity.Event(UserActivityType.API_KEY_USED, AuthActivity.API_KEY_AUTHENTICATED), "authentication",
                new AuthActivity.Event(UserActivityType.API_KEY_USED, AuthActivity.API_KEY_AUTHENTICATION_FAILED),
                "authentication");
        assertThat(AuthActivity.EVENTS).containsExactlyInAnyOrderElementsOf(expected.keySet());
        for (AuthActivity.Event event : AuthActivity.EVENTS) {
            UserActivityEventEntity created = create(sanitizer, UserActivityRecord.builder()
                    .type(event.type()).action(event.action()).userId("alice").build());
            assertThat(created.getDetailsJson())
                    .as("scope of %s %s", event.type(), event.action())
                    .startsWith("{\"scope\":\"" + expected.get(event) + "\"");
        }
    }

    // отказ в доступе пишется под действием маршрута — его различает стабильный код, по нему же и область
    @Test
    void denialScopeFollowsTheStableCode() {
        assertThat(scopeOf("access_denied_role", null)).isEqualTo("authorization");
        assertThat(scopeOf("access_denied_foreign_object", null)).isEqualTo("authorization");
        assertThat(scopeOf("access_denied", null)).isEqualTo("authorization");
        assertThat(scopeOf("http_409", AuthActivity.EXTERNAL_GATE)).isEqualTo("authorization");
        // экраном запрос отброшен до всякой проверки — это не проверка прав
        assertThat(scopeOf("request_rejected", null)).isEqualTo("request_filter");
        // без учётных данных установление личности не состоялось — это не авторизация
        assertThat(scopeOf("unauthenticated", null)).isEqualTo("authentication");
        // колбэк внешнего гейта: машина не прошла аутентификацию токеном
        assertThat(scopeOf("access_denied", AuthActivity.EXTERNAL_GATE)).isEqualTo("authentication");
        assertThat(scopeOf(null, null)).isEqualTo("authorization");
        assertThat(AuthActivity.DENIAL_CODES).containsExactlyInAnyOrder("access_denied", "access_denied_role",
                "access_denied_foreign_object", "request_rejected", "unauthenticated");
    }

    @Test
    void eventOutsideTheAuthGroupCarriesNoScope() {
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                .action("projects.update").userId("alice").build()).getDetailsJson()).isNull();
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION)
                .action("projects.update").userId("alice").details(Map.of("k", "v")).build()).getDetailsJson())
                .isEqualTo("{\"k\":\"v\"}");
    }

    // вход, выход и отказ входа собираются раньше ответа: код ответа известен из самого события
    @Test
    void statusCodeOfEventsAssembledBeforeTheResponseIsKnownFromTheEvent() {
        assertThat(create(sanitizer, login("alice")).getStatusCode()).isEqualTo(200);
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.LOGOUT)
                .action(AuthActivity.LOGOUT).userId("alice").build()).getStatusCode()).isEqualTo(204);
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED)
                .action(AuthActivity.LOGIN).userId("n•••• (7)").build()).getStatusCode()).isEqualTo(401);
    }

    @Test
    void recordedResponseCodeIsKeptOverTheKnownOne() {
        // отклонённый до службы вход отвечает 400, а не 401
        UserActivityEventEntity rejected = UserActivityEventFactory.create(UserActivityRecord.builder()
                        .type(UserActivityType.LOGIN_FAILED).action(AuthActivity.LOGIN).userId("bob").build(),
                new ActivityRequestContext("203.0.113.1", "UA", "POST", "/api/auth/login", "req", 400), sanitizer,
                Instant.EPOCH, "node-1");
        assertThat(rejected.getStatusCode()).isEqualTo(400);
    }

    // вход по токену внешнего провайдера: способ входа — из точки захвата, а не из типа события; сессией служит отпечаток токена
    @Test
    void providerLoginKeepsItsAuthMethodAndTheTokenFingerprintAsTheSession() {
        ActivityRequestContext foreign = new ActivityRequestContext("203.0.113.42", "UA/1", "GET", "/api/projects",
                "req-1", 200, "session-of-another-user", "session");
        UserActivityEventEntity login = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN).action(AuthActivity.LOGIN).userId("alice").authMethod("oidc")
                .entityType("auth_session").entityId("0123456789abcdef").build(), foreign, sanitizer, Instant.EPOCH, "node-1");

        assertThat(login.getAuthMethod()).isEqualTo("oidc");
        assertThat(login.getSessionId()).isEqualTo("0123456789abcdef");
        // запрос мог принести чужой токен сессии — способ входа события он не подменяет
        assertThat(login.getStatusCode()).isEqualTo(200);
    }

    @Test
    void upstreamRequestIdOfATrustedProxyIsStoredInDetails() {
        ActivityRequestContext context = new ActivityRequestContext("203.0.113.42", "UA/1", "GET", "/api/projects",
                "req-1", 200, null, null, "edge-7f3a");
        UserActivityEventEntity event = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.USER_VIEW).action("projects.get").userId("alice")
                .details(Map.of("view_kind", "resource")).build(), context, sanitizer, Instant.EPOCH, "node-1");

        // идентификатор самого события — серверный; идентификатор прокси — только деталь
        assertThat(event.getRequestId()).isEqualTo("req-1");
        assertThat(event.getDetailsJson()).isEqualTo("{\"view_kind\":\"resource\",\"upstream_request_id\":\"edge-7f3a\"}");
    }

    @Test
    void scopeStandsFirstAndSurvivesTheLimitOfDetailKeys() {
        Map<String, Object> many = new LinkedHashMap<>();
        for (int i = 0; i < 45; i++) {
            many.put("key_" + i, "v");
        }
        UserActivityEventEntity event = create(sanitizer, UserActivityRecord.builder().type(UserActivityType.LOGIN_FAILED)
                .action(AuthActivity.LOGIN).userId("alice").details(many).build());

        assertThat(event.getDetailsJson()).startsWith("{\"scope\":\"authentication\"").contains("_truncated");
    }

    private static String scopeOf(String errorCode, String entityType) {
        return UserActivityEventFactory.scopeOf(UserActivityType.ACCESS_DENIED, "http.get", errorCode, entityType);
    }

    private static UserActivityRecord login(String username) {
        return UserActivityRecord.builder().type(UserActivityType.LOGIN).action(AuthActivity.LOGIN)
                .userId(username).entityType("auth_session").entityId("11111111-1111-1111-1111-111111111111")
                .details(Map.of("expires_at", "2026-12-22T00:00:00Z")).build();
    }

    @Test
    void apiKeyNameWithASecretAssignmentIsMaskedInEveryColumn() {
        UserActivityEventEntity created = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.ADMIN_SETTINGS_CHANGED).action("api_key.created").userId("alice")
                .entityType("api_key").entityId("11111111-1111-1111-1111-111111111111")
                .entityTitle("r4Bkey pk=r4Bkeytok_1").details(Map.of("name", "r4Bkey pk=r4Bkeytok_1")).build());

        // имя ключа вводит пользователь: заголовок объекта и поле имени — с маскировкой присвоения
        assertThat(created.getEntityTitleSnapshot()).isEqualTo("r4Bkey [redacted]");
        assertThat(created.getDetailsJson()).isEqualTo("{\"name\":\"r4Bkey [redacted]\"}");
    }

    @Test
    void everyTextColumnIsFreeOfLineBreaksControlAndBidiSigns() {
        // отображаемое имя и название вводит пользователь; путь, агент и сессию приносит запрос
        String forged = "Bob\n2026-12-17T10:00:00Z;DELETE;admin;ok;\r\u0000\u202E\u2028\u200B";
        ActivityRequestContext context = new ActivityRequestContext("203.0.113.\u0000 42", "UA/\u202E1\r\nx",
                "GE\u0000T", "/api/runs?\u0000x=1\u2028y", "req\u0000-1", 200, "session\u0000-id", "sess\u202Eion");
        UserActivityEventEntity event = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION).action("projects.update").userId("bo\u0000b\n").displayName(forged)
                .entityType("project").entityId("p\u00001").entityTitle("proj\nINJECTED,LINE\u0000\u202E")
                .errorCode("code\u0000\n").errorMessage("line one\u0000\nline two\u202E").onBehalfOf("system\u0000")
                .context(context).build(), context, sanitizer, Instant.EPOCH, "node\u0000-1");

        // перевод строки не вставляет в журнал свою строку; нулевой знак не доходит до базы
        assertThat(event.getUserId()).isEqualTo("bob");
        assertThat(event.getUsernameSnapshot()).isEqualTo("Bob2026-12-17T10:00:00Z;DELETE;admin;ok;");
        assertThat(event.getEntityId()).isEqualTo("p1");
        assertThat(event.getEntityTitleSnapshot()).isEqualTo("projINJECTED,LINE");
        assertThat(event.getErrorCode()).isEqualTo("code");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getOnBehalfOf()).isEqualTo("system");
        assertThat(event.getIp()).isEqualTo("203.0.113. 42");
        assertThat(event.getUserAgent()).isEqualTo("UA/1x");
        assertThat(event.getHttpMethod()).isEqualTo("GET");
        assertThat(event.getHttpPath()).isEqualTo("/api/runs?x=1y");
        assertThat(event.getRequestId()).isEqualTo("req-1");
        assertThat(event.getSessionId()).isEqualTo("session-id");
        assertThat(event.getAuthMethod()).isEqualTo("session");
        assertThat(event.getSourceNode()).isEqualTo("node-1");
        assertThat(List.of(event.getUserId(), event.getUsernameSnapshot(), event.getAction(), event.getEntityType(),
                event.getEntityId(), event.getEntityTitleSnapshot(), event.getErrorCode(),
                event.getSessionId(), event.getAuthMethod(), event.getSourceNode(), event.getIp(), event.getUserAgent(),
                event.getHttpMethod(), event.getHttpPath(), event.getRequestId(), event.getOnBehalfOf()))
                .isNotEmpty().allSatisfy(column -> assertThat(column)
                        .doesNotContain("\u0000").doesNotContain("\n").doesNotContain("\r")
                        .doesNotContain("\u202E").doesNotContain("\u2028").doesNotContain("\u200B"));
    }

    @Test
    void loneSurrogatesDoNotReachTheRowEvenWhenTheCutSplitsAPair() {
        // пара суррогатов стоит на границе ширины колонки: знак вне BMP не рвётся
        String name = "a".repeat(127) + "\uD83D\uDE00" + "tail";
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId(name).build())
                .getUserId()).isEqualTo("a".repeat(127));
        // одиночный суррогат во введённом значении
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .entityType("project").entityId("id\uD800x").entityTitle("t\uDC00itle\uDBFF").build()))
                .satisfies(event -> {
                    assertThat(event.getEntityId()).isEqualTo("idx");
                    assertThat(event.getEntityTitleSnapshot()).isEqualTo("title");
                });
    }

    private static UserActivityRecord record(String onBehalfOf) {
        return UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .onBehalfOf(onBehalfOf).build();
    }
}
