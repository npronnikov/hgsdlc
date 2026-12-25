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

    /**
     * Способ входа, когда точка захвата знает его точнее, чем контекст запроса: у событий входа
     * ({@code LOGIN}, {@code LOGIN_FAILED}) контекст запроса не читается —
     * запрос мог прийти с чужим токеном. null — правило типа события (вход по паролю) либо контекст.
     */
    String authMethod;

    @Builder.Default
    boolean scheduled = false;

    @Builder.Default
    int coalesceCount = 1;

    /**
     * Заранее заданный идентификатор события: итог сбоя доставки получает его из своего содержания,
     * чтобы повтор после падения процесса не стал второй строкой журнала. Null — случайный.
     */
    UUID id;

    /**
     * Называет ли событие существующую учётную запись — там, где {@code userId} задаёт клиент.
     * Null — выводится из {@code userId}; false — введённый текст не принадлежит никакой учётной записи,
     * и событие не занимает долю бюджета слияния, приберегнутую для отказов, которые её называют.
     */
    Boolean namesAccount;
}
