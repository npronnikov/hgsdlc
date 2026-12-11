package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

/**
 * Строка журнала ↔ контракт события. Строку собирает точка захвата (с обрезкой по колонкам),
 * контракт из неё получает адаптер хранилища.
 */
public final class UserActivityEventMapper {

    private UserActivityEventMapper() {
    }

    public static UserActivityEvent toContract(UserActivityEventEntity entity) {
        return new UserActivityEvent(
                UserActivityEvent.SCHEMA_VERSION,
                entity.getId(),
                entity.getOccurredAt(),
                entity.getUserId(),
                entity.getUsernameSnapshot(),
                entity.getEventType().name(),
                entity.getAction(),
                entity.getEntityType(),
                entity.getEntityId(),
                entity.getEntityTitleSnapshot(),
                entity.getProjectId(),
                entity.getResult().name(),
                entity.getErrorCode(),
                entity.getIp(),
                entity.getUserAgent(),
                entity.getHttpMethod(),
                entity.getHttpPath(),
                entity.getRequestId(),
                entity.getStatusCode(),
                entity.getOnBehalfOf(),
                entity.isScheduled(),
                entity.getCoalesceCount(),
                UserActivityEventJson.readDetails(entity.getDetailsJson()),
                entity.getSessionId(),
                entity.getAuthMethod(),
                entity.getSourceNode(),
                entity.getErrorMessage());
    }
}
