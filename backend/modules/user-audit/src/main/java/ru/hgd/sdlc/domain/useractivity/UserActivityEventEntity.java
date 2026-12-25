package ru.hgd.sdlc.domain.useractivity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Строка журнала действий пользователей — таблица {@code audit.user_activity_events}. Таблица только
 * дополняется: обновления строк нет, удаление — исключительно очисткой по сроку хранения. Читается и
 * пишется адаптерами журнала через JDBC: в persistence unit платформы строка не участвует, потому
 * что база журнала — своё подключение и может быть отдельной физической базой.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserActivityEventEntity {
    private UUID id;

    /** Монотонный номер из sequence: курсор пагинации и tie-breaker при равном occurred_at. */
    private long seq;

    private Instant occurredAt;

    /** Момент записи строки в базу — часами базы, не узла: срок хранения считают от него. */
    private Instant storedAt;

    /** Актёр — имя учётной записи; для расписания — автор расписания. */
    private String userId;

    private String usernameSnapshot;

    private UserActivityType eventType;

    private String action;

    private String entityType;

    private String entityId;

    private String entityTitleSnapshot;

    private UUID projectId;

    private ActivityResult result;

    private String errorCode;

    /** Текст ошибки после маскировки — там, где результат неуспешный. */
    private String errorMessage;

    /** Сессия входа, в рамках которой произошло действие. */
    private String sessionId;

    /** Способ входа: session, oidc, api_key. */
    private String authMethod;

    /** Инстанс, записавший событие: хост или под. */
    private String sourceNode;

    /** Хранится полностью, без обрезки и хеширования. */
    private String ip;

    private String userAgent;

    private String httpMethod;

    private String httpPath;

    private String requestId;

    private Integer statusCode;

    /** Кто фактически выполнил действие, когда актёр — не он: "system" для расписания. */
    private String onBehalfOf;

    private boolean scheduled;

    private int coalesceCount;

    private String detailsJson;

    /** Версия схемы контракта, которой записана строка. */
    private int schemaVersion;
}
