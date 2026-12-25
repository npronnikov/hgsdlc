package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

/**
 * Событие, пришедшее по контракту (топик), проходит тем же путём, что и захват по HTTP: фабрика события
 * (границы колонок, очистка текста) и маскировка секретов. Тип и результат уже проверены контрактом.
 */
public final class UserActivityContractNormalizer {

    private UserActivityContractNormalizer() {
    }

    public static UserActivityEvent normalize(UserActivityEvent event, ActivityDetailsSanitizer sanitizer) {
        UserActivityRecord record = UserActivityRecord.builder()
                .id(event.id())
                .type(UserActivityType.valueOf(event.eventType()))
                .action(event.action())
                .userId(event.userId())
                .displayName(event.usernameSnapshot())
                .entityType(event.entityType())
                .entityId(event.entityId())
                .entityTitle(event.entityTitle())
                .projectId(event.projectId())
                .result(ActivityResult.valueOf(event.result()))
                .errorCode(event.errorCode())
                .errorMessage(event.errorMessage())
                .details(event.details())
                .onBehalfOf(event.onBehalfOf())
                .authMethod(event.authMethod())
                .scheduled(event.scheduled())
                .coalesceCount(event.coalesceCount())
                .build();
        ActivityRequestContext context = new ActivityRequestContext(event.ip(), event.userAgent(), event.httpMethod(),
                event.httpPath(), event.requestId(), event.statusCode(), event.sessionId(), event.authMethod(), null);
        return UserActivityEventMapper.toContract(
                UserActivityEventFactory.create(record, context, sanitizer, event.occurredAt(), event.sourceNode()));
    }
}
