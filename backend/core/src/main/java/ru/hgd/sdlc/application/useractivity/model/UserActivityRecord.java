package ru.hgd.sdlc.application.useractivity.model;

import lombok.Builder;
import lombok.Value;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.Map;
import java.util.UUID;

/**
 * Одно действие, которое надо записать в журнал. Заполняется точкой захвата;
 * контекст запроса, если не задан, берётся из текущего HTTP-запроса.
 */
@Value
@Builder(toBuilder = true)
public class UserActivityRecord {
    /** Актёр не назван: запрос отклонён до аутентификации. */
    public static final String ANONYMOUS = "anonymous";

    UserActivityType type;

    /** Имя действия: {@code run.launched}, {@code schedules.pause}, … */
    String action;

    /** Имя учётной записи актёра; null — только для анонимных действий (неудачный вход). */
    String userId;

    /** Отображаемое имя на момент действия; null — использовать userId. */
    String displayName;

    String entityType;
    String entityId;
    String entityTitle;
    UUID projectId;

    ActivityRequestContext context;

    @Builder.Default
    ActivityResult result = ActivityResult.SUCCESS;

    String errorCode;

    /** Текст ошибки в полном виде (после маскировки) — для событий с неуспешным результатом. */
    String errorMessage;

    /** Попадает в details_json через санитизацию: секреты по ключу и по значению замаскируются. */
    Map<String, Object> details;

    /** Кто фактически выполнил действие, когда актёр — не он: "system" для расписания. */
    String onBehalfOf;

    @Builder.Default
    boolean scheduled = false;

    @Builder.Default
    int coalesceCount = 1;
}
