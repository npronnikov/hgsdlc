package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Строка журнала, прочитанная из базы: {@code seq} и за ним те же колонки, что пишет INSERT, и {@code stored_at} — её ставит база. */
final class UserActivityRows {

    static final String COLUMNS = "seq, " + String.join(", ", UserActivityRowCells.COLUMNS) + ", stored_at";
    /** Строка без деталей: колонка не бывает пустой, пустой объект и есть «нет деталей». */
    private static final String NO_DETAILS = "{}";

    private UserActivityRows() {
    }

    static UserActivityEventEntity map(ResultSet row) throws SQLException {
        return UserActivityEventEntity.builder()
                .seq(row.getLong("seq"))
                .id(identifier(row, "id"))
                .occurredAt(row.getObject("occurred_at", OffsetDateTime.class).toInstant())
                .storedAt(row.getObject("stored_at", OffsetDateTime.class).toInstant())
                .userId(row.getString("user_id"))
                .usernameSnapshot(row.getString("username_snapshot"))
                .eventType(UserActivityType.valueOf(row.getString("event_type")))
                .action(row.getString("action"))
                .entityType(row.getString("entity_type"))
                .entityId(row.getString("entity_id"))
                .entityTitleSnapshot(row.getString("entity_title_snapshot"))
                .projectId(identifier(row, "project_id"))
                .result(ActivityResult.valueOf(row.getString("result")))
                .errorCode(row.getString("error_code"))
                .ip(row.getString("ip"))
                .userAgent(row.getString("user_agent"))
                .httpMethod(row.getString("http_method"))
                .httpPath(row.getString("http_path"))
                .requestId(row.getString("request_id"))
                .statusCode(row.getObject("status_code", Integer.class))
                .onBehalfOf(row.getString("on_behalf_of"))
                .scheduled(row.getBoolean("is_scheduled"))
                .coalesceCount(row.getInt("coalesce_count"))
                .detailsJson(details(row.getString("details_json")))
                .sessionId(row.getString("session_id"))
                .authMethod(row.getString("auth_method"))
                .sourceNode(row.getString("source_node"))
                .errorMessage(row.getString("error_message"))
                .schemaVersion(row.getInt("schema_version"))
                .build();
    }

    /** Текст details как он хранится; пустой объект — событие без деталей. */
    static String details(String stored) {
        return stored == null || NO_DETAILS.equals(stored.trim()) ? null : stored;
    }

    /** Момент {@code timestamptz} подставляется со смещением UTC: без него драйвер трактует его в поясе сервера. */
    static OffsetDateTime instant(Instant time) {
        return time == null ? null : OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    static UUID identifier(ResultSet row, String column) throws SQLException {
        return uuid(row.getObject(column));
    }

    /** Идентификатор из базы: драйверы отдают его объектом UUID, но байтовый вид тоже приводим к каноническому. */
    static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong());
        }
        return (UUID) value;
    }
}
