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
            EnumSet.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED, UserActivityType.SESSION_EXPIRED);
    private static final String SESSION_AUTH_METHOD = "session";
    /** Входы учётной записи прервал администратор, а не истёк их срок. */
    static final String SESSION_TERMINATED_ACTION = "auth.session.terminated";
    /** Исполнитель запроса по API-ключу — имя ключа; тот же вид у всех точек захвата. */
    private static final String API_KEY_EXECUTOR = "api_key:";
    private static final String ATTEMPTED_USERNAME = "attempted_username";

    private UserActivityEventFactory() {
    }

    /**
     * Событие входа по паролю не берёт из запроса ни актёра, ни сессию: запрос мог прийти с чужим токеном.
     * Принудительное завершение чужих входов — не вход: тип у него тот же, а актёр и сессия — запрос администратора.
     */
    static boolean isPasswordLogin(UserActivityType type, String action) {
        boolean terminatedByAdministrator = type == UserActivityType.SESSION_EXPIRED
                && SESSION_TERMINATED_ACTION.equals(action);
        return PASSWORD_LOGIN_EVENTS.contains(type) && !terminatedByAdministrator;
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
            // из типа события, а сессия — только выданная входом, никогда та, чей токен принёс запрос
            sessionId = "auth_session".equals(entityType) ? entityId : null;
            authMethod = SESSION_AUTH_METHOD;
        } else if (sessionId == null && "auth_session".equals(entityType)) {
            // у событий входа и выхода сессия — сама сущность события
            sessionId = entityId;
        }
        // платформа пишет системные события и в потоке запроса человека (согласование гейта): его сессия — не актёр события
        boolean system = record.getType().category() == ActivityCategory.SYSTEM && SYSTEM_ACTOR.equals(userId);
        if (system) {
            sessionId = null;
            authMethod = null;
        }
        return storable(UserActivityEventEntity.builder()
                .id(UUID.randomUUID())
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
                .errorMessage(JournalText.cut(blankToNull(sanitized(sanitizer, withoutSql(record.getErrorMessage()))), 500))
                .sessionId(JournalText.cut(sessionId, 64))
                .authMethod(JournalText.cut(authMethod, 16))
                .sourceNode(JournalText.cut(blankToNull(JournalText.clean(sourceNode)), 128))
                .ip(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.ip())), 64))
                .userAgent(context == null ? null : JournalText.cut(sanitized(sanitizer, context.userAgent()), 512))
                .httpMethod(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.httpMethod())), 8))
                .httpPath(JournalText.cut(sanitized(sanitizer, context == null ? null : context.httpPath()), 512))
                .requestId(context == null ? null : JournalText.cut(blankToNull(JournalText.clean(context.requestId())), 64))
                .statusCode(context == null ? null : context.statusCode())
                .onBehalfOf(JournalText.cut(onBehalfOf(sanitizer, record.getOnBehalfOf()), 128))
                .scheduled(record.isScheduled())
                .coalesceCount(Math.max(1, record.getCoalesceCount()))
                .detailsJson(sanitizer.toJson(storableDetails(singleLineLogin(record.getDetails()))))
                .schemaVersion(UserActivityEvent.SCHEMA_VERSION)
                .build());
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

    /**
     * Как Spring называет команду SQL в сообщении исключения доступа к данным:
     * {@code SQL [..]}, {@code bad SQL grammar [..]}, {@code uncategorized SQLException [..]}.
     */
    private static final List<String> SQL_MARKERS = List.of("SQL [", "bad SQL grammar [", "SQLException [");
    private static final String EXECUTING = "executing ";
    private static final String SQL_STATEMENT_LABEL = "SQL statement";
    private static final String NESTED_EXCEPTION = "nested exception is";

    /**
     * Текст ошибки — без команды SQL. Spring и драйверы приводят в сообщении исключения доступа
     * к данным весь оператор, а текст ошибки уходит в журнал, который читают и выгружают. Остаётся
     * первая строка без оператора и без повтора вложенного исключения; текст без команды не меняется.
     */
    static String withoutSql(String message) {
        if (message == null) {
            return message;
        }
        String text = stripSqlStatements(message);
        int label = text.indexOf(SQL_STATEMENT_LABEL);
        if (label >= 0) {
            text = text.substring(0, label).replaceAll("[;\\s]+$", "");
        }
        int nested = text.indexOf(NESTED_EXCEPTION);
        if (nested >= 0) {
            text = text.substring(0, nested).replaceAll("[;\\s]+$", "");
        }
        if (text.equals(message)) {
            return message;
        }
        int lineEnd = text.indexOf('\n');
        return (lineEnd < 0 ? text : text.substring(0, lineEnd)).strip();
    }

    /** Убирает каждый названный Spring оператор — вместе со скобками, в том числе вложенными, и разделителем после него. */
    private static String stripSqlStatements(String message) {
        StringBuilder text = new StringBuilder(message.length());
        int copied = 0;
        int at;
        while ((at = statementAt(message, copied)) >= 0) {
            int close = closeBracket(message, message.indexOf('[', at));
            if (close < 0) {
                break;
            }
            text.append(message, copied, at);
            int keep = text.length();
            if (text.subSequence(Math.max(0, keep - EXECUTING.length()), keep).equals(EXECUTING)) {
                text.setLength(keep - EXECUTING.length());
            }
            copied = close + 1;
            // разделитель после оператора не нужен: перед ним уже есть свой
            if (message.startsWith("; ", copied)) {
                copied += 2;
            } else if (copied < message.length() && message.charAt(copied) == ' ') {
                copied++;
            }
        }
        text.append(message, copied, message.length());
        return text.toString();
    }

    /** Начало ближайшего оператора после {@code from}: первый из маркеров; -1 — оператора больше нет. */
    private static int statementAt(String message, int from) {
        int nearest = -1;
        for (String marker : SQL_MARKERS) {
            int at = message.indexOf(marker, from);
            if (at >= 0 && (nearest < 0 || at < nearest)) {
                nearest = at;
            }
        }
        return nearest;
    }

    /** Позиция закрывающей скобки команды: в самом операторе скобки тоже встречаются. */
    private static int closeBracket(String message, int open) {
        int depth = 0;
        for (int i = open; i < message.length(); i++) {
            char sign = message.charAt(i);
            if (sign == '[') {
                depth++;
            } else if (sign == ']' && --depth == 0) {
                return i;
            }
        }
        return -1;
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
