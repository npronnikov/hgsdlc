package ru.hgd.sdlc.domain.useractivity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Строка журнала действий пользователей. Таблица только дополняется: обновления строк нет,
 * удаление — исключительно очисткой по сроку хранения.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "user_activity_events")
public class UserActivityEventEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    /** Монотонный номер из sequence: курсор пагинации и tie-breaker при равном occurred_at. */
    @Column(nullable = false, updatable = false, insertable = false)
    private long seq;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    /** Актёр — имя учётной записи; для расписания — автор расписания. */
    @Column(name = "user_id", nullable = false, updatable = false, length = 128)
    private String userId;

    @Column(name = "username_snapshot", nullable = false, updatable = false, length = 128)
    private String usernameSnapshot;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    @Enumerated(EnumType.STRING)
    private UserActivityType eventType;

    @Column(nullable = false, updatable = false, length = 128)
    private String action;

    @Column(name = "entity_type", updatable = false, length = 64)
    private String entityType;

    @Column(name = "entity_id", updatable = false, length = 128)
    private String entityId;

    @Column(name = "entity_title_snapshot", updatable = false, length = 255)
    private String entityTitleSnapshot;

    @Column(name = "project_id", updatable = false)
    private UUID projectId;

    @Column(nullable = false, updatable = false, length = 16)
    @Enumerated(EnumType.STRING)
    private ActivityResult result;

    @Column(name = "error_code", updatable = false, length = 128)
    private String errorCode;

    /** Текст ошибки после маскировки — там, где результат неуспешный. */
    @Column(name = "error_message", updatable = false, length = 500)
    private String errorMessage;

    /** Сессия входа, в рамках которой произошло действие. */
    @Column(name = "session_id", updatable = false, length = 64)
    private String sessionId;

    /** Способ входа: session, oidc, api_key. */
    @Column(name = "auth_method", updatable = false, length = 16)
    private String authMethod;

    /** Инстанс, записавший событие: хост или под. */
    @Column(name = "source_node", updatable = false, length = 128)
    private String sourceNode;

    /** Хранится полностью, без обрезки и хеширования. */
    @Column(updatable = false, length = 64)
    private String ip;

    @Column(name = "user_agent", updatable = false, length = 512)
    private String userAgent;

    @Column(name = "http_method", updatable = false, length = 8)
    private String httpMethod;

    @Column(name = "http_path", updatable = false, length = 512)
    private String httpPath;

    @Column(name = "request_id", updatable = false, length = 64)
    private String requestId;

    @Column(name = "status_code", updatable = false)
    private Integer statusCode;

    /** Кто фактически выполнил действие, когда актёр — не он: "system" для расписания. */
    @Column(name = "on_behalf_of", updatable = false, length = 128)
    private String onBehalfOf;

    @Column(name = "is_scheduled", nullable = false, updatable = false)
    private boolean scheduled;

    @Column(name = "coalesce_count", nullable = false, updatable = false)
    private int coalesceCount;

    @Column(name = "details_json", updatable = false, columnDefinition = "TEXT")
    private String detailsJson;

    /** Версия схемы контракта, которой записана строка; у строк, записанных до появления колонки, — 1. */
    @Column(name = "schema_version", nullable = false, updatable = false, insertable = false)
    private int schemaVersion;

    /** Хеш содержимого строки; пусто у строк, записанных до появления цепочки. */
    @Column(name = "row_hash", updatable = false, insertable = false, length = 68)
    private String rowHash;

    /** Хеш предыдущей строки цепочки; пусто у первой строки цепочки и у строк вне её. */
    @Column(name = "prev_hash", updatable = false, insertable = false, length = 68)
    private String prevHash;
}
