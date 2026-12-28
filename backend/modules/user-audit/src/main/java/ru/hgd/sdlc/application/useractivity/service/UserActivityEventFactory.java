package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.model.UserActivityText;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Собирает строку журнала из записи точки захвата. Каждый текстовый столбец проходит один путь:
 * очистка от недопустимых знаков ({@link JournalText#clean}), маскировка, усечение до ширины
 * столбца — именно в этом порядке: усечение до маскировки оставляло обрывок секрета, который
 * шаблоны уже не узнают.
 */
final class UserActivityEventFactory {

    private static final String SYSTEM_ACTOR = "system";

    /**
     * События входа по логину и паролю: запрос, в котором они случаются, этим входом ещё
     * не аутентифицирован — токен или API-ключ в нём мог прийти чужой.
     */
    private static final Set<UserActivityType> PASSWORD_LOGIN_EVENTS =
            EnumSet.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED);
    private static final String SESSION_AUTH_METHOD = "session";
    /** Ключ {@code details.scope}: к чему относится событие группы входа и доступа. */
    static final String SCOPE = "scope";
    /** Установление личности: вход, неудачный вход, проверка предъявленных учётных данных. */
    static final String SCOPE_AUTHENTICATION = "authentication";
    /** Проверка прав того, кто уже прошёл установление личности. */
    static final String SCOPE_AUTHORIZATION = "authorization";
    /** Жизненный цикс входа без установления личности: выход, истечение и принудительное завершение. */
    static final String SCOPE_SESSION = "session";
    /** Запрос отброшен до всякой проверки. */
    static final String SCOPE_REQUEST_FILTER = "request_filter";
    /** Идентификатор запроса, присланный доверенным обратным прокси; идентификатором события он не становится. */
    static final String UPSTREAM_REQUEST_ID = "upstream_request_id";
    private static final int LOGIN_OK = 200;
    private static final int LOGOUT_NO_CONTENT = 204;
    private static final int UNAUTHORIZED = 401;
    /** Исполнитель запроса по API-ключу — имя ключа; тот же вид у всех точек захвата. */
    private static final String API_KEY_EXECUTOR = "api_key:";
    private static final String ATTEMPTED_USERNAME = "attempted_username";

    private UserActivityEventFactory() {
    }

    /** Событие входа по паролю не берёт из запроса ни актёра, ни сессию: запрос мог прийти с чужим токеном. */
    static boolean isPasswordLogin(UserActivityType type, String action) {
        return PASSWORD_LOGIN_EVENTS.contains(type);
    }

    static UserActivityEventEntity create(UserActivityRecord record, ActivityRequestContext context,
                                          ActivityDetailsSanitizer sanitizer, Instant now, String sourceNode) {
        String userId = JournalText.cut(blankToNull(JournalText.clean(record.getUserId())), 128);
        if (userId == null) {
            userId = UserActivityRecord.ANONYMOUS;
        }
        String displayName = JournalText.cut(blankToNull(JournalText.clean(record.getDisplayName())), 128);
        String action = JournalText.cut(blankToNull(JournalText.clean(record.getAction())), 128);
        if (action == null) {
            action = record.getType().name().toLowerCase(Locale.ROOT);
        }
        String path = context == null ? null : context.httpPath();
        String entityType = JournalText.cut(blankToNull(JournalText.clean(record.getEntityType())), 64);
        // идентификатор из пути или из ответа вводит клиент: как заголовок и путь, он маскируется до усечения
        String entityId = blankToNull(JournalText.cut(sanitized(sanitizer, record.getEntityId()), 128));
        String sessionId = context == null ? null : blankToNull(JournalText.clean(context.sessionId()));
        String authMethod = context == null ? null : blankToNull(JournalText.clean(context.authMethod()));
        if (isPasswordLogin(record.getType(), record.getAction())) {
            // вход по паролю происходит до того, как запрос аутентифицирован этим входом: способ входа известен
            // из типа события, а сессия — только выданная входом, никогда та, чей токен принёс запрос.
            // Точка захвата знает способ точнее (вход по токену внешнего провайдера) — тогда его и пишет
            sessionId = "auth_session".equals(entityType) ? entityId : null;
            authMethod = record.getAuthMethod() == null || record.getAuthMethod().isBlank()
                    ? SESSION_AUTH_METHOD : record.getAuthMethod();
        } else if (sessionId == null && "auth_session".equals(entityType)) {
            // у событий входа и выхода сессия — сама сущность события
            sessionId = entityId;
        }
        // платформа пишет системные события и в потоке запроса человека (действие вызвало интеграцию, компонент отказал):
        // его сессия — не актёр события
        boolean system = record.getType().category() == ActivityCategory.SYSTEM && SYSTEM_ACTOR.equals(userId);
        if (system) {
            sessionId = null;
            authMethod = null;
        }
        // код ответа известен из самого события, пока ответ ещё не записан; записанный ответ точнее
        Integer statusCode = context == null ? null : context.statusCode();
        if (statusCode == null) {
            statusCode = knownStatus(record);
        }
        String scope = scopeOf(record.getType(), record.getAction(), record.getErrorCode(), record.getEntityType());
        return storable(UserActivityEventEntity.builder()
                .id(record.getId() != null ? record.getId() : UUID.randomUUID())
                .occurredAt(now)
                .userId(userId)
                .usernameSnapshot(displayName == null ? userId : displayName)
                .eventType(record.getType())
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .entityTitleSnapshot(JournalText.cut(sanitized(sanitizer, record.getEntityTitle()), 255))
                .projectId(record.getProjectId())
                .result(record.getResult() == null ? ActivityResult.SUCCESS : record.getResult())
                .errorCode(JournalText.cut(blankToNull(JournalText.clean(record.getErrorCode())), 128))
                // текст ошибки не хранится: у события есть только стабильный код
                .sessionId(JournalText.cut(sessionId, 64))
                .authMethod(JournalText.cut(authMethod, 16))
                .sourceNode(JournalText.cut(blankToNull(JournalText.clean(sourceNode)), 128))
                .ip(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.ip())), 64))
                .userAgent(context == null ? null : JournalText.cut(sanitized(sanitizer, context.userAgent()), 512))
                .httpMethod(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.httpMethod())), 8))
                .httpPath(JournalText.cut(sanitized(sanitizer, context == null ? null : context.httpPath()), 512))
                .requestId(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.requestId())), 64))
                .statusCode(statusCode)
                .onBehalfOf(JournalText.cut(onBehalfOf(sanitizer, record.getOnBehalfOf()), 128))
                .scheduled(record.isScheduled())
                .coalesceCount(Math.max(1, record.getCoalesceCount()))
                .detailsJson(sanitizer.toJson(storableDetails(singleLineLogin(
                        classified(record.getDetails(), scope, context)))))
                .schemaVersion(UserActivityEvent.SCHEMA_VERSION)
                .build());
    }

    /** Код ответа, который событие получит наверняка: код известен из типа и действия события. */
    private static Integer knownStatus(UserActivityRecord record) {
        return switch (record.getType()) {
            case LOGIN -> LOGIN_OK;
            case LOGOUT -> LOGOUT_NO_CONTENT;
            // вход отклонён — ответ 401; отклонённый до службы (ошибка валидации) приходит с готовым кодом
            case LOGIN_FAILED -> UNAUTHORIZED;
            default -> null;
        };
    }

    /**
     * Область события группы входа и доступа: её пишут явно, а не выводят из категории — в категории
     * входа лежат и отказы в доступе. {@code ACCESS_DENIED} — почти всегда проверка прав уже вошедшего;
     * установлением личности отказ является, только когда входа не было (запрос без учётных данных,
     * колбэк внешнего гейта с неверным токеном). Событие не из группы — null.
     */
    static String scopeOf(UserActivityType type, String action, String errorCode, String entityType) {
        return switch (type) {
            case LOGIN, LOGIN_FAILED, API_KEY_USED -> SCOPE_AUTHENTICATION;
            case LOGOUT -> SCOPE_SESSION;
            case ACCESS_DENIED -> accessDeniedScope(errorCode, entityType);
            default -> null;
        };
    }

    private static String accessDeniedScope(String errorCode, String entityType) {
        String code = errorCode == null ? "" : errorCode;
        if (AuthActivity.REQUEST_REJECTED.equals(code)) {
            return SCOPE_REQUEST_FILTER;
        }
        if (AuthActivity.UNAUTHENTICATED.equals(code)) {
            return SCOPE_AUTHENTICATION;
        }
        // анонимный отказ на открытом маршруте колбэка — машина не прошла аутентификацию токеном
        if (AuthActivity.DENIED.equals(code) && AuthActivity.EXTERNAL_GATE.equals(entityType)) {
            return SCOPE_AUTHENTICATION;
        }
        return SCOPE_AUTHORIZATION;
    }

    /** Детали события: область первой — предел числа ключей её не снимет, — затем детали точки захвата, затем идентификатор прокси. */
    private static Map<String, Object> classified(Map<String, Object> details, String scope, ActivityRequestContext context) {
        String upstream = context == null ? null : context.upstreamRequestId();
        if (scope == null && upstream == null) {
            return details;
        }
        Map<String, Object> classified = new LinkedHashMap<>();
        if (scope != null) {
            classified.put(SCOPE, scope);
        }
        if (details != null) {
            classified.putAll(details);
        }
        if (upstream != null) {
            classified.put(UPSTREAM_REQUEST_ID, upstream);
        }
        return classified;
    }

    /** Значения деталей — тоже текст события: знак, которого база не хранит, убирается и в них. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> storableDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return details;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        details.forEach((key, value) -> copy.put(UserActivityText.storable(key), storableValue(value)));
        return copy;
    }

    private static Object storableValue(Object value) {
        if (value instanceof String text) {
            return UserActivityText.storable(text);
        }
        if (value instanceof Map<?, ?> map) {
            return storableDetails((Map<String, Object>) map);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(UserActivityEventFactory::storableValue).toList();
        }
        return value;
    }

    /**
     * Каждая текстовая колонка — без знаков, которых база не хранит ({@link UserActivityText}):
     * в журнале, в топике и в выгрузке на диск событие одно и то же, а усечение выше могло оставить
     * половину суррогатной пары.
     */
    private static UserActivityEventEntity storable(UserActivityEventEntity event) {
        event.setUserId(UserActivityText.storable(event.getUserId()));
        event.setUsernameSnapshot(UserActivityText.storable(event.getUsernameSnapshot()));
        event.setAction(UserActivityText.storable(event.getAction()));
        event.setEntityType(UserActivityText.storable(event.getEntityType()));
        event.setEntityId(UserActivityText.storable(event.getEntityId()));
        event.setEntityTitleSnapshot(UserActivityText.storable(event.getEntityTitleSnapshot()));
        event.setErrorCode(UserActivityText.storable(event.getErrorCode()));
        event.setErrorMessage(UserActivityText.storable(event.getErrorMessage()));
        event.setIp(UserActivityText.storable(event.getIp()));
        event.setUserAgent(UserActivityText.storable(event.getUserAgent()));
        event.setHttpMethod(UserActivityText.storable(event.getHttpMethod()));
        event.setHttpPath(UserActivityText.storable(event.getHttpPath()));
        event.setRequestId(UserActivityText.storable(event.getRequestId()));
        event.setOnBehalfOf(UserActivityText.storable(event.getOnBehalfOf()));
        event.setDetailsJson(UserActivityText.storable(event.getDetailsJson()));
        event.setSessionId(UserActivityText.storable(event.getSessionId()));
        event.setAuthMethod(UserActivityText.storable(event.getAuthMethod()));
        event.setSourceNode(UserActivityText.storable(event.getSourceNode()));
        return event;
    }

    /** Логин, который пытались предъявить, записывается одной строкой — как и {@code user_id}. */
    private static Map<String, Object> singleLineLogin(Map<String, Object> details) {
        if (details == null || !(details.get(ATTEMPTED_USERNAME) instanceof String login)) {
            return details;
        }
        Map<String, Object> copy = new LinkedHashMap<>(details);
        copy.put(ATTEMPTED_USERNAME, JournalText.clean(login));
        return copy;
    }

    /** Идентификатор сущности, название, путь запроса и агент клиента — маскируются до усечения. */
    /** Текст, который вводит клиент или внешняя система: очистка, затем маскировка. */
    private static String sanitized(ActivityDetailsSanitizer sanitizer, String value) {
        String text = blankToNull(JournalText.clean(value));
        return text == null ? null : sanitizer.sanitizeValue(text);
    }

    /** {@code api_key:<имя ключа>}: маскируется имя — приставку вида исполнителя иначе съест шаблон «api_key: значение». */
    private static String onBehalfOf(ActivityDetailsSanitizer sanitizer, String value) {
        String behalf = blankToNull(JournalText.clean(value));
        if (behalf == null || !behalf.startsWith(API_KEY_EXECUTOR)) {
            return behalf == null ? null : sanitizer.sanitizeValue(behalf);
        }
        String name = sanitized(sanitizer, behalf.substring(API_KEY_EXECUTOR.length()));
        return name == null ? sanitized(sanitizer, behalf) : API_KEY_EXECUTOR + name;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
