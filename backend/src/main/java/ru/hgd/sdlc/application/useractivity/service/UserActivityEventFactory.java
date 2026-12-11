package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Собирает строку журнала из записи точки захвата: усекает поля до размеров колонок. */
final class UserActivityEventFactory {

    static final String ANONYMOUS = "anonymous";

    /** События входа по логину и паролю: запрос, в котором они случаются, ещё не аутентифицирован. */
    private static final Set<UserActivityType> PASSWORD_LOGIN_EVENTS =
            EnumSet.of(UserActivityType.LOGIN, UserActivityType.LOGIN_FAILED, UserActivityType.SESSION_EXPIRED);
    private static final String SESSION_AUTH_METHOD = "session";

    private UserActivityEventFactory() {
    }

    static UserActivityEventEntity create(UserActivityRecord record, ActivityRequestContext context,
                                          ActivityDetailsSanitizer sanitizer, Instant now, String sourceNode) {
        String userId = cut(blankToNull(record.getUserId()), 128);
        if (userId == null) {
            userId = ANONYMOUS;
        }
        String displayName = cut(blankToNull(record.getDisplayName()), 128);
        String action = cut(blankToNull(record.getAction()), 128);
        if (action == null) {
            action = record.getType().name().toLowerCase(Locale.ROOT);
        }
        String path = context == null ? null : context.httpPath();
        String entityType = cut(blankToNull(record.getEntityType()), 64);
        String entityId = cut(blankToNull(record.getEntityId()), 128);
        // у событий входа и выхода сессия — сама сущность события
        String sessionId = context == null ? null : blankToNull(context.sessionId());
        if (sessionId == null && "auth_session".equals(entityType)) {
            sessionId = entityId;
        }
        String authMethod = context == null ? null : blankToNull(context.authMethod());
        if (authMethod == null && PASSWORD_LOGIN_EVENTS.contains(record.getType())) {
            // вход по паролю происходит до того, как запрос аутентифицирован: способ входа известен из типа события
            authMethod = SESSION_AUTH_METHOD;
        }
        return UserActivityEventEntity.builder()
                .id(UUID.randomUUID())
                .occurredAt(now)
                .userId(userId)
                .usernameSnapshot(displayName == null ? userId : displayName)
                .eventType(record.getType())
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .entityTitleSnapshot(cut(sanitized(sanitizer, record.getEntityTitle()), 255))
                .projectId(record.getProjectId())
                .result(record.getResult() == null ? ActivityResult.SUCCESS : record.getResult())
                .errorCode(cut(blankToNull(record.getErrorCode()), 128))
                .errorMessage(cut(blankToNull(sanitizer.sanitizeValue(record.getErrorMessage())), 500))
                .sessionId(cut(sessionId, 64))
                .authMethod(cut(authMethod, 16))
                .sourceNode(cut(blankToNull(sourceNode), 128))
                .ip(context == null ? null : cut(blankToNull(context.ip()), 64))
                .userAgent(context == null ? null : cut(sanitized(sanitizer, context.userAgent()), 512))
                .httpMethod(context == null ? null : cut(blankToNull(context.httpMethod()), 8))
                .httpPath(cut(sanitized(sanitizer, path), 512))
                .requestId(context == null ? null : cut(blankToNull(context.requestId()), 64))
                .statusCode(context == null ? null : context.statusCode())
                .onBehalfOf(cut(blankToNull(record.getOnBehalfOf()), 128))
                .scheduled(record.isScheduled())
                .coalesceCount(Math.max(1, record.getCoalesceCount()))
                .detailsJson(sanitizer.toJson(record.getDetails()))
                .build();
    }

    /** Название сущности, путь запроса и агент клиента — маскируются до усечения. */
    private static String sanitized(ActivityDetailsSanitizer sanitizer, String value) {
        return value == null || value.isBlank() ? null : sanitizer.sanitizeValue(value);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
