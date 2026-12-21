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
    void errorMessageDoesNotCarryTheSqlStatement() {
        String jdbc = "PreparedStatementCallback; SQL [select uaee1_0_.id from user_activity_events e0_ "
                + "where e0_.action = 'x[1]']; ERROR: relation \"user_activity_events\" does not exist";
        assertThat(create(sanitizer, failed(jdbc)).getErrorMessage())
                .isEqualTo("PreparedStatementCallback; ERROR: relation \"user_activity_events\" does not exist");
        String jpa = "JDBC exception executing SQL [select uaee1_0_.id from user_activity_events e0_] "
                + "[ERROR: relation \"user_activity_events\" does not exist]; nested exception is "
                + "org.hibernate.exception.SQLGrammarException: JDBC exception executing SQL [select] [ERROR: relation]";
        assertThat(create(sanitizer, failed(jpa)).getErrorMessage())
                .isEqualTo("JDBC exception [ERROR: relation \"user_activity_events\" does not exist]");
        assertThat(UserActivityEventFactory.withoutSql("StatementCallback; bad SQL grammar [select a from t]; "
                + "Table \"T\" not found; SQL statement:\nselect a from t [42102-224]"))
                .isEqualTo("StatementCallback; Table \"T\" not found");
        // текст драйвера: причина, а за меткой — повтор оператора
        assertThat(UserActivityEventFactory.withoutSql("Table \"T\" not found; SQL statement:\nselect a from t [42102-224]"))
                .isEqualTo("Table \"T\" not found");
        // многострочный оператор тоже уходит целиком
        assertThat(UserActivityEventFactory.withoutSql("JDBC exception executing SQL [select a,\n  b from t] [ERROR: x]"))
                .isEqualTo("JDBC exception [ERROR: x]");
        // прочий текст ошибки не меняется, кроме перевода строки: колонка хранит текст одной строкой
        assertThat(create(sanitizer, failed("line one\nline two")).getErrorMessage()).isEqualTo("line oneline two");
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
        assertThat(event.getErrorMessage()).isEqualTo("ошибка  в тексте");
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
        // остальные детали — на своих местах
        assertThat(failed.getDetailsJson()).isEqualTo("{\"attempted_username\":\"nobody\",\"reason\":\"invalid_credentials\"}");
    }

    @Test
    void loginMadeOnlyOfControlSignsIsAnonymous() {
        UserActivityEventEntity failed = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED).userId("\u0000\u001f")
                .details(Map.of("attempted_username", "")).build());

        assertThat(failed.getUserId()).isEqualTo("anonymous");
        assertThat(failed.getDetailsJson()).isEqualTo("{\"attempted_username\":\"\"}");
    }

    @Test
    void apiKeyNameWithASecretAssignmentIsMaskedInEveryColumn() {
        UserActivityEventEntity created = create(sanitizer, UserActivityRecord.builder()
                .type(UserActivityType.SECRET_VIEW).action("api_key.created").userId("alice")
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
        assertThat(event.getErrorMessage()).isEqualTo("line oneline two");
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
                event.getEntityId(), event.getEntityTitleSnapshot(), event.getErrorCode(), event.getErrorMessage(),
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

    @Test
    void secretSplitByALineBreakIsMaskedWhole() {
        // управляющий знак внутри секрета не даёт шаблону увидеть его целиком: он снимается до маскировки
        assertThat(create(sanitizer, UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .result(ActivityResult.FAILURE).errorMessage("failed for tok=ab\ncd and more").build()).getErrorMessage())
                .isEqualTo("failed for [redacted] and more");
    }

    private static UserActivityRecord record(String onBehalfOf) {
        return UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).userId("alice")
                .onBehalfOf(onBehalfOf).build();
    }
}
