package ru.hgd.sdlc.application.useractivity.model;

import lombok.Builder;
import lombok.Value;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Фильтры страницы журнала. Пустые поля не применяются; область задаёт сервер по зрителю. */
@Value
@Builder(toBuilder = true)
public class UserActivityQuery {
    String userId;
    Set<String> eventTypes;
    Set<ActivityCategory> categories;
    UUID projectId;
    String entityType;
    String entityId;
    ActivityResult result;
    Instant from;
    Instant to;
    String search;
    /** Непрозрачный курсор следующей страницы. */
    String cursor;

    @Builder.Default
    int limit = 50;
}
